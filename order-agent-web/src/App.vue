<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElConfigProvider, ElMessage } from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import TopBar from './components/TopBar.vue'
import ChatPane from './components/ChatPane.vue'
import TracePane from './components/TracePane.vue'
import ApprovalLedgerPane from './components/ApprovalLedgerPane.vue'
import {
  fetchAdminLedger,
  fetchAppConfig,
  fetchPendingApprovals,
  fetchThreadState,
  resetDemoEnvironment,
  submitApprovalDecision
} from './api/client'
import { ApiHttpError, buildEventKey, cancelThreadRun, fetchThreadEvents, streamChat } from './api/sse'
import type {
  AgentMode,
  AgentStreamEvent,
  AppConfigResponse,
  ApprovalDecisionAction,
  ApprovalTaskDto,
  ChatMessageItem,
  DemoPlaybook,
  LedgerTabKey,
  MetricsSnapshot,
  PolicyGuardVerdict,
  SemanticTone,
  ThreadView,
  TraceItem
} from './types/agent'
import { resolveDecisionStamp, statusLabel, toneForStatus } from './types/agent'

const config = ref<AppConfigResponse | null>(null)
const configError = ref(false)
const adminBase = ref('http://localhost:8081')

const mode = ref<AgentMode>('graph')
const orderId = ref('ORD-A-001')
const userId = ref('USR-2001')
const message = ref('')

const threadId = ref<string | null>(null)
const threadLabel = ref('未开始')
const threadTone = ref<SemanticTone>('muted')
const threadState = ref<ThreadView | null>(null)
const threadEvents = ref<AgentStreamEvent[]>([])

const running = ref(false)
const resetting = ref(false)
const decision = ref<string | null>(null)
const finalStatus = ref<string | null>(null)
const resumed = ref(false)
const citations = ref<string[]>([])
const metrics = ref<MetricsSnapshot | null>(null)
const guardVerdict = ref<PolicyGuardVerdict | null>(null)

const messages = ref<ChatMessageItem[]>([])
const traces = ref<TraceItem[]>([])

const approvals = ref<ApprovalTaskDto[]>([])
const approvalsError = ref<string | null>(null)
const decidingIds = reactive<Record<string, boolean>>({})

const ledgerTab = ref<LedgerTabKey>('ledger')
const ledgerRows = ref<Record<string, unknown>[]>([])
const ledgerError = ref<string | null>(null)

let abortController: AbortController | null = null
let pollTimer: number | null = null
let seqCounter = 0
let streamingMessageId: string | null = null
const seenEvents = new Set<string>()

const canCancel = computed(() => running.value && Boolean(threadId.value))

function nextId(prefix: string): string {
  seqCounter += 1
  return `${prefix}-${seqCounter}`
}

function updateThreadBadge(label: string, tone: SemanticTone): void {
  threadLabel.value = label
  threadTone.value = tone
}

function resetRunView(keepThreadId: boolean): void {
  messages.value = []
  traces.value = []
  metrics.value = null
  guardVerdict.value = null
  decision.value = null
  finalStatus.value = null
  resumed.value = false
  citations.value = []
  streamingMessageId = null
  seenEvents.clear()
  if (!keepThreadId) {
    threadId.value = null
    threadState.value = null
    threadEvents.value = []
  }
}

function appendUserMessage(text: string, meta?: string): void {
  messages.value.push({
    id: nextId('user'),
    role: 'user',
    label: '买家申请',
    text,
    meta
  })
}

function upsertStreamingAgentToken(chunk: string): void {
  if (!chunk) return
  if (streamingMessageId) {
    const target = messages.value.find((m) => m.id === streamingMessageId)
    if (target) {
      target.text += chunk
      return
    }
  }
  const id = nextId('agent')
  streamingMessageId = id
  messages.value.push({
    id,
    role: 'agent',
    label: 'Agent 回复',
    text: chunk,
    tone: 'muted',
    streaming: true
  })
}

function finalizeAgentMessage(options: {
  label: string
  text: string
  tone: SemanticTone
  stampText?: string
  stampTone?: SemanticTone
  citationIds?: string[]
}): void {
  const stamp = options.stampText
    ? { text: options.stampText, tone: options.stampTone ?? options.tone }
    : undefined

  if (streamingMessageId) {
    const target = messages.value.find((m) => m.id === streamingMessageId)
    streamingMessageId = null
    if (target) {
      target.label = options.label
      target.text = options.text
      target.tone = options.tone
      target.stamp = stamp
      target.citations = options.citationIds?.length ? [...options.citationIds] : undefined
      target.streaming = false
      return
    }
  }

  messages.value.push({
    id: nextId('agent'),
    role: 'agent',
    label: options.label,
    text: options.text,
    tone: options.tone,
    stamp,
    citations: options.citationIds?.length ? [...options.citationIds] : undefined,
    streaming: false
  })
}

function extractNumber(meta: Record<string, unknown>, ...keys: string[]): number | undefined {
  for (const key of keys) {
    const val = meta[key]
    if (typeof val === 'number' && Number.isFinite(val)) return val
    if (typeof val === 'string' && val.trim() !== '' && Number.isFinite(Number(val))) {
      return Number(val)
    }
  }
  return undefined
}

function handleStreamEvent(event: AgentStreamEvent): void {
  if (!event || !event.type) return

  if (event.type !== 'token') {
    const key = buildEventKey(event)
    if (seenEvents.has(key)) return
    seenEvents.add(key)
  }

  const meta = event.metadata ?? {}

  switch (event.type) {
    case 'thread': {
      if (event.threadId) {
        threadId.value = event.threadId
      }
      updateThreadBadge('运行中', 'muted')
      break
    }
    case 'node': {
      traces.value.push({ id: nextId('trace'), kind: 'node', event })
      if (event.node === 'finalize' && String(meta.phase ?? '') === 'exit') {
        traces.value.push({
          id: nextId('trace'),
          kind: 'end',
          event: {
            ...event,
            content: finalStatus.value || 'COMPLETED'
          }
        })
      }
      break
    }
    case 'citation': {
      const clauseId = meta.clauseId ?? meta.clause_id
      if (clauseId) {
        const idText = String(clauseId)
        if (!citations.value.includes(idText)) {
          citations.value.push(idText)
        }
      }
      traces.value.push({ id: nextId('trace'), kind: 'citation', event })
      break
    }
    case 'guard': {
      const dec = meta.decision ? String(meta.decision) : 'UNKNOWN'
      decision.value = dec
      guardVerdict.value = {
        decision: dec,
        ruleCode: meta.rule_code ? String(meta.rule_code) : meta.ruleCode ? String(meta.ruleCode) : undefined,
        policyVersion: meta.policy_version
          ? String(meta.policy_version)
          : meta.policyVersion
            ? String(meta.policyVersion)
            : undefined,
        reason: meta.reason ? String(meta.reason) : undefined,
        amountCents: extractNumber(meta, 'amount_cents', 'amountCents'),
        approvedAmountCents: extractNumber(meta, 'approved_amount_cents', 'approvedAmountCents')
      }
      traces.value.push({ id: nextId('trace'), kind: 'guard', event })
      break
    }
    case 'tool_call': {
      traces.value.push({ id: nextId('trace'), kind: 'tool_call', event })
      break
    }
    case 'tool_result': {
      traces.value.push({ id: nextId('trace'), kind: 'tool_result', event })
      break
    }
    case 'interrupt': {
      traces.value.push({ id: nextId('trace'), kind: 'interrupt', event })
      void loadApprovals()
      break
    }
    case 'resumed': {
      resumed.value = true
      traces.value.push({ id: nextId('trace'), kind: 'resumed', event })
      break
    }
    case 'token': {
      if (event.content) {
        upsertStreamingAgentToken(event.content)
      }
      break
    }
    case 'cancelled': {
      finalStatus.value = 'CANCELLED'
      finalizeAgentMessage({
        label: '运行已取消',
        text: event.content || '请求已取消，未提交任何退款或审批预占。',
        tone: 'muted',
        stampText: '已取消',
        stampTone: 'muted'
      })
      traces.value.push({ id: nextId('trace'), kind: 'cancelled', event })
      updateThreadBadge('已取消', 'muted')
      break
    }
    case 'error': {
      finalStatus.value = 'FAILED'
      finalizeAgentMessage({
        label: '运行失败',
        text: event.content || '处理失败',
        tone: 'deny',
        stampText: '处理异常',
        stampTone: 'deny'
      })
      traces.value.push({ id: nextId('trace'), kind: 'error', event })
      updateThreadBadge('处理异常', 'deny')
      break
    }
    case 'final': {
      finalStatus.value = String(meta.status ?? 'COMPLETED')
      const stamp = resolveDecisionStamp({
        finalStatus: finalStatus.value,
        decision: decision.value,
        resumed: resumed.value
      })
      finalizeAgentMessage({
        label: 'Agent 回复',
        text: event.content ?? '',
        tone: stamp.tone,
        stampText: stamp.text,
        stampTone: stamp.tone,
        citationIds: citations.value
      })
      updateThreadBadge(statusLabel(finalStatus.value), toneForStatus(finalStatus.value))
      void loadLedger(ledgerTab.value)
      break
    }
    case 'metrics': {
      metrics.value = {
        llmMode: meta.llmMode ? String(meta.llmMode) : meta.llm_mode ? String(meta.llm_mode) : undefined,
        latencyMs: extractNumber(meta, 'latencyMs', 'latency_ms'),
        ttftMs: extractNumber(meta, 'ttftMs', 'ttft_ms'),
        promptTokens: extractNumber(meta, 'promptTokens', 'prompt_tokens'),
        completionTokens: extractNumber(meta, 'completionTokens', 'completion_tokens'),
        steps: extractNumber(meta, 'steps')
      }
      break
    }
    default:
      break
  }
}

async function loadConfig(): Promise<void> {
  try {
    const data = await fetchAppConfig()
    config.value = data
    configError.value = false
    if (data.mcpAdminBaseUrl) {
      adminBase.value = String(data.mcpAdminBaseUrl).replace(/\/+$/, '')
    }
  } catch {
    configError.value = true
  }
}

async function loadApprovals(): Promise<void> {
  try {
    approvals.value = await fetchPendingApprovals('PENDING')
    approvalsError.value = null
  } catch (error) {
    approvalsError.value = error instanceof Error ? error.message : '网络错误'
  }
}

async function loadLedger(tab: LedgerTabKey): Promise<void> {
  try {
    ledgerRows.value = await fetchAdminLedger(adminBase.value, tab)
    ledgerError.value = null
  } catch (error) {
    ledgerRows.value = []
    ledgerError.value = error instanceof Error ? error.message : '网络错误'
  }
}

async function refreshThreadSummary(targetThreadId: string | null): Promise<void> {
  if (!targetThreadId) return
  try {
    const state = await fetchThreadState(targetThreadId)
    if (state) {
      threadState.value = state
      updateThreadBadge(statusLabel(state.status), toneForStatus(state.status))
    }
  } catch {
    // keep current badge
  }
  try {
    threadEvents.value = await fetchThreadEvents(targetThreadId)
  } catch {
    // ignore transient replay error
  }
}

async function replayThread(targetThreadId: string, switchThread: boolean): Promise<void> {
  if (!targetThreadId) return
  if (switchThread && threadId.value && threadId.value !== targetThreadId) {
    resetRunView(false)
  }
  threadId.value = targetThreadId
  try {
    const events = await fetchThreadEvents(targetThreadId)
    threadEvents.value = events
    for (const ev of events) {
      // On replay, skip token events when final event follows so replay never double-renders
      if (ev.type === 'token') continue
      handleStreamEvent(ev)
    }
    await refreshThreadSummary(targetThreadId)
  } catch (error) {
    ElMessage.error(
      `回放会话事件失败：${error instanceof Error ? error.message : '网络错误'}`
    )
  }
}

async function submitChat(): Promise<void> {
  if (running.value) return
  const cleanUserId = userId.value.trim()
  const cleanOrderId = orderId.value.trim()
  const cleanMessage = message.value.trim()
  if (!cleanUserId || !cleanMessage) {
    ElMessage.warning('用户 ID 和申请内容不能为空')
    return
  }

  resetRunView(false)
  appendUserMessage(
    cleanMessage,
    `${cleanOrderId || '无订单号'} · ${cleanUserId} · ${mode.value}`
  )
  running.value = true
  updateThreadBadge('运行中', 'muted')
  abortController = new AbortController()

  try {
    await streamChat(
      {
        userId: cleanUserId,
        orderId: cleanOrderId || null,
        message: cleanMessage,
        mode: mode.value
      },
      {
        signal: abortController.signal,
        onEvent: handleStreamEvent
      }
    )
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      finalizeAgentMessage({
        label: '运行已取消',
        text: '已停止接收本次运行的事件流。',
        tone: 'muted',
        stampText: '已取消',
        stampTone: 'muted'
      })
    } else if (error instanceof ApiHttpError) {
      finalStatus.value = 'FAILED'
      finalizeAgentMessage({
        label: '请求失败',
        text: error.message,
        tone: 'deny',
        stampText: '处理异常',
        stampTone: 'deny'
      })
      updateThreadBadge('处理异常', 'deny')
    } else {
      finalStatus.value = 'FAILED'
      finalizeAgentMessage({
        label: '连接中断',
        text: `无法继续读取事件流：${error instanceof Error ? error.message : String(error)}`,
        tone: 'deny',
        stampText: '处理异常',
        stampTone: 'deny'
      })
      updateThreadBadge('处理异常', 'deny')
    }
  } finally {
    abortController = null
    running.value = false
    if (threadId.value) {
      await refreshThreadSummary(threadId.value)
    }
    void loadApprovals()
    void loadLedger(ledgerTab.value)
  }
}

function runPlaybook(playbook: DemoPlaybook): void {
  if (running.value) return
  orderId.value = playbook.orderId
  userId.value = playbook.userId
  message.value = playbook.message
  void submitChat()
}

async function cancelActiveRun(): Promise<void> {
  if (!running.value) return
  const currentThreadId = threadId.value
  if (currentThreadId) {
    try {
      await cancelThreadRun(currentThreadId)
    } catch {
      // local abort still closes stream
    }
  }
  abortController?.abort()
  ElMessage.info('已请求取消本次运行')
  if (currentThreadId) {
    window.setTimeout(() => {
      void refreshThreadSummary(currentThreadId)
    }, 400)
  }
  void loadApprovals()
  void loadLedger(ledgerTab.value)
}

async function handleApprovalDecision(payload: {
  approvalId: string
  decision: ApprovalDecisionAction
  approvedAmountCents?: number
}): Promise<void> {
  const { approvalId, decision: action, approvedAmountCents } = payload
  decidingIds[approvalId] = true
  try {
    const comment =
      action === 'REJECT'
        ? '主管在演示台拒绝'
        : action === 'MODIFY'
          ? '主管改额批准'
          : '主管批准'
    const outcome = await submitApprovalDecision(approvalId, {
      decision: action,
      approvedAmountCents,
      supervisorId: 'UI-DESK',
      comment
    })

    if (outcome.kind === 'conflict') {
      ElMessage.warning(`该审批已处理（${outcome.existingStatus}），未重复执行`)
      await loadApprovals()
      await loadLedger(ledgerTab.value)
      return
    }

    if (outcome.kind === 'error') {
      ElMessage.error(`审批失败：${outcome.message}`)
      return
    }

    const { result } = outcome
    ElMessage.success(
      `已处理：${statusLabel(result.approval?.status)}，会话 ${statusLabel(result.threadStatus)}`
    )
    await replayThread(result.threadId, true)
    await loadApprovals()
    await loadLedger(ledgerTab.value)
  } catch (error) {
    ElMessage.error(
      `审批请求失败：${error instanceof Error ? error.message : '网络错误'}`
    )
  } finally {
    decidingIds[approvalId] = false
  }
}

async function handleResetDemo(): Promise<void> {
  if (running.value) return
  resetting.value = true
  try {
    await resetDemoEnvironment(adminBase.value)
    resetRunView(false)
    updateThreadBadge('未开始', 'muted')
    ElMessage.success('演示数据已重置')
    await Promise.all([loadApprovals(), loadLedger(ledgerTab.value)])
  } catch {
    ElMessage.error(`重置失败：无法连接 ${adminBase.value}`)
  } finally {
    resetting.value = false
  }
}

function handleLedgerTabChange(tab: LedgerTabKey): void {
  ledgerTab.value = tab
  void loadLedger(tab)
}

function refreshAll(): void {
  void loadApprovals()
  void loadLedger(ledgerTab.value)
  if (threadId.value) {
    void refreshThreadSummary(threadId.value)
  }
}

onMounted(async () => {
  await loadConfig()
  void loadApprovals()
  void loadLedger(ledgerTab.value)
  pollTimer = window.setInterval(() => {
    if (!document.hidden) {
      void loadApprovals()
    }
  }, 5000)
})

onBeforeUnmount(() => {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer)
    pollTimer = null
  }
  abortController?.abort()
})
</script>

<template>
  <ElConfigProvider :locale="zhCn">
    <div class="console-shell">
      <TopBar
        :config="config"
        :config-error="configError"
        :mode="mode"
        :thread-id="threadId"
        :thread-label="threadLabel"
        :thread-tone="threadTone"
        :running="running"
        :resetting="resetting"
        @update:mode="mode = $event"
        @reset="handleResetDemo"
      />

      <main class="desk">
        <ChatPane
          :order-id="orderId"
          :user-id="userId"
          :message="message"
          :mode="mode"
          :running="running"
          :can-cancel="canCancel"
          :messages="messages"
          @update:order-id="orderId = $event"
          @update:user-id="userId = $event"
          @update:message="message = $event"
          @run-playbook="runPlaybook"
          @submit="submitChat"
          @cancel="cancelActiveRun"
        />

        <TracePane
          :traces="traces"
          :metrics="metrics"
          :guard-verdict="guardVerdict"
        />

        <ApprovalLedgerPane
          :approvals="approvals"
          :approvals-error="approvalsError"
          :deciding-ids="decidingIds"
          :thread-state="threadState"
          :thread-events="threadEvents"
          :ledger-tab="ledgerTab"
          :ledger-rows="ledgerRows"
          :ledger-error="ledgerError"
          :admin-base="adminBase"
          @refresh-all="refreshAll"
          @sync-thread="threadId && replayThread(threadId, false)"
          @update:ledger-tab="handleLedgerTabChange"
          @decide="handleApprovalDecision"
        />
      </main>
    </div>
  </ElConfigProvider>
</template>
