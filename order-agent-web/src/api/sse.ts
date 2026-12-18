import type { AgentChatRequest, AgentStreamEvent, ThreadView } from '../types/agent'

export class ApiHttpError extends Error {
  readonly status: number

  constructor(status: number, message: string) {
    super(message)
    this.name = 'ApiHttpError'
    this.status = status
  }
}

export function parseSseBlock(block: string): AgentStreamEvent | null {
  const dataLines: string[] = []
  for (const line of String(block ?? '').split(/\r?\n/)) {
    if (line.startsWith('data:')) {
      let payload = line.slice(5)
      if (payload.startsWith(' ')) {
        payload = payload.slice(1)
      }
      dataLines.push(payload)
    }
  }
  if (!dataLines.length) {
    return null
  }
  try {
    return JSON.parse(dataLines.join('\n')) as AgentStreamEvent
  } catch {
    return null
  }
}

export function buildEventKey(event: AgentStreamEvent): string {
  const meta = event.metadata ?? {}
  return [
    event.threadId ?? '',
    event.type ?? '',
    event.timestamp ?? '',
    event.node ?? '',
    String(meta.phase ?? ''),
    String(meta.name ?? ''),
    String(meta.clauseId ?? meta.clause_id ?? ''),
    event.content ?? ''
  ].join('|')
}

export interface StreamChatOptions {
  signal?: AbortSignal
  onEvent: (event: AgentStreamEvent) => void
}

export async function streamChat(
  request: AgentChatRequest,
  options: StreamChatOptions
): Promise<void> {
  const response = await fetch('/api/chat/stream', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream'
    },
    body: JSON.stringify(request),
    signal: options.signal
  })

  if (!response.ok) {
    let detail = `请求失败 (${response.status})`
    try {
      const failure = (await response.json()) as { error?: string }
      if (failure?.error) {
        detail = failure.error
      }
    } catch {
      // response body is not JSON
    }
    throw new ApiHttpError(response.status, detail)
  }

  if (!response.body) {
    throw new Error('响应不包含事件流内容')
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''

  while (true) {
    const { done, value } = await reader.read()
    if (done) {
      break
    }
    buffer += decoder.decode(value, { stream: true })
    let match: RegExpExecArray | null
    while ((match = /\r?\n\r?\n/.exec(buffer)) !== null) {
      const block = buffer.slice(0, match.index)
      buffer = buffer.slice(match.index + match[0].length)
      const event = parseSseBlock(block)
      if (event) {
        options.onEvent(event)
      }
    }
  }

  const trailing = buffer + decoder.decode()
  if (trailing.trim()) {
    const last = parseSseBlock(trailing)
    if (last) {
      options.onEvent(last)
    }
  }
}

export async function fetchThreadEvents(threadId: string): Promise<AgentStreamEvent[]> {
  const response = await fetch(`/api/threads/${encodeURIComponent(threadId)}/events`, {
    headers: { Accept: 'text/event-stream' }
  })
  if (!response.ok) {
    throw new ApiHttpError(response.status, `读取会话事件失败 (${response.status})`)
  }
  const text = await response.text()
  const events: AgentStreamEvent[] = []
  for (const block of text.split(/\r?\n\r?\n/)) {
    const parsed = parseSseBlock(block)
    if (parsed) {
      events.push(parsed)
    }
  }
  return events
}

export async function cancelThreadRun(threadId: string): Promise<ThreadView | null> {
  const response = await fetch(`/api/threads/${encodeURIComponent(threadId)}/cancel`, {
    method: 'POST',
    headers: { Accept: 'application/json' }
  })
  if (!response.ok) {
    return null
  }
  return (await response.json()) as ThreadView
}
