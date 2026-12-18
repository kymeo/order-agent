import type {
  AppConfigResponse,
  ApprovalDecisionRequest,
  ApprovalDecisionResult,
  ApprovalTaskDto,
  LedgerTabKey,
  ThreadView
} from '../types/agent'

export type ApprovalSubmitOutcome =
  | { kind: 'ok'; result: ApprovalDecisionResult }
  | { kind: 'conflict'; existingStatus: string; approval?: ApprovalTaskDto }
  | { kind: 'error'; message: string }

export async function fetchAppConfig(): Promise<AppConfigResponse> {
  const response = await fetch('/api/config', {
    headers: { Accept: 'application/json' }
  })
  if (!response.ok) {
    throw new Error(`HTTP ${response.status}`)
  }
  return (await response.json()) as AppConfigResponse
}

export async function fetchThreadState(threadId: string): Promise<ThreadView | null> {
  const response = await fetch(`/api/threads/${encodeURIComponent(threadId)}`, {
    headers: { Accept: 'application/json' }
  })
  if (!response.ok) {
    return null
  }
  return (await response.json()) as ThreadView
}

export async function fetchPendingApprovals(status = 'PENDING'): Promise<ApprovalTaskDto[]> {
  const query = status ? `?status=${encodeURIComponent(status)}` : ''
  const response = await fetch(`/api/approvals${query}`, {
    headers: { Accept: 'application/json' }
  })
  if (!response.ok) {
    throw new Error(`HTTP ${response.status}`)
  }
  const data = (await response.json()) as unknown
  return Array.isArray(data) ? (data as ApprovalTaskDto[]) : []
}

export async function submitApprovalDecision(
  approvalId: string,
  body: ApprovalDecisionRequest
): Promise<ApprovalSubmitOutcome> {
  const response = await fetch(`/api/approvals/${encodeURIComponent(approvalId)}/decision`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'application/json'
    },
    body: JSON.stringify(body)
  })

  if (response.status === 409) {
    let existingStatus = 'UNKNOWN'
    let approval: ApprovalTaskDto | undefined
    try {
      const conflict = (await response.json()) as { approval?: ApprovalTaskDto }
      approval = conflict.approval
      if (conflict.approval?.status) {
        existingStatus = String(conflict.approval.status)
      }
    } catch {
      // ignore non-json
    }
    return { kind: 'conflict', existingStatus, approval }
  }

  if (!response.ok) {
    let message = `HTTP ${response.status}`
    try {
      const failure = (await response.json()) as { error?: string }
      if (failure?.error) {
        message = failure.error
      }
    } catch {
      // ignore non-json
    }
    return { kind: 'error', message }
  }

  const result = (await response.json()) as ApprovalDecisionResult
  return { kind: 'ok', result }
}

export async function fetchAdminLedger(
  adminBase: string,
  tab: LedgerTabKey
): Promise<Record<string, unknown>[]> {
  const normalizedBase = adminBase.replace(/\/+$/, '')
  const response = await fetch(`${normalizedBase}/api/admin/${tab}`, {
    headers: { Accept: 'application/json' }
  })
  if (!response.ok) {
    throw new Error(`HTTP ${response.status}`)
  }
  const rows = (await response.json()) as unknown
  return Array.isArray(rows) ? (rows as Record<string, unknown>[]) : []
}

export async function resetDemoEnvironment(adminBase: string): Promise<void> {
  const normalizedBase = adminBase.replace(/\/+$/, '')
  const response = await fetch(`${normalizedBase}/api/admin/demo/reset`, {
    method: 'POST'
  })
  if (!response.ok) {
    throw new Error(`HTTP ${response.status}`)
  }
}
