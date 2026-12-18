export type AgentMode = 'graph' | 'react'

export type LlmMode = 'real' | 'offline-rule' | string

export type SemanticTone = 'pass' | 'hold' | 'deny' | 'muted'

export interface AppConfigResponse {
  mcpAdminBaseUrl: string
  llmMode: LlmMode
  model: string
  businessDate?: string
}

export interface AgentChatRequest {
  threadId?: string
  ticketId?: string
  userId: string
  orderId?: string | null
  message: string
  mode: AgentMode
}

export type AgentStreamEventType =
  | 'thread'
  | 'node'
  | 'citation'
  | 'guard'
  | 'tool_call'
  | 'tool_result'
  | 'interrupt'
  | 'resumed'
  | 'cancelled'
  | 'token'
  | 'final'
  | 'metrics'
  | 'error'

export interface AgentStreamEvent {
  type: AgentStreamEventType | string
  threadId?: string
  traceId?: string
  node?: string
  content?: string | null
  metadata?: Record<string, unknown>
  timestamp?: string
}

export type PolicyDecision =
  | 'AUTO_APPROVE_FAST'
  | 'AUTO_APPROVE_AUDITED'
  | 'REQUIRE_HITL'
  | 'DENY'
  | 'APPROVED'
  | string

export type ThreadStatus =
  | 'RUNNING'
  | 'WAITING_APPROVAL'
  | 'COMPLETED'
  | 'REJECTED'
  | 'CANCELLED'
  | 'FAILED'
  | string

export interface ThreadView {
  threadId: string
  ticketId?: string | null
  userId?: string | null
  orderId?: string | null
  shopId?: string | null
  status: ThreadStatus
  approvalId?: string | null
  updatedAt?: string | null
  [key: string]: unknown
}

export type ApprovalStatus =
  | 'PENDING'
  | 'APPROVED'
  | 'MODIFIED_AND_APPROVED'
  | 'REJECTED'
  | 'CANCELLED'
  | string

export interface ApprovalTaskDto {
  approvalId: string
  threadId: string
  ticketId: string
  orderId: string
  shopId?: string | null
  requestedAmountCents: number
  approvedAmountCents?: number | null
  ruleCode?: string | null
  reason?: string | null
  status: ApprovalStatus
  supervisorId?: string | null
  supervisorComment?: string | null
  createdAt?: string | null
  decidedAt?: string | null
}

export type ApprovalDecisionAction = 'APPROVE' | 'MODIFY' | 'REJECT'

export interface ApprovalDecisionRequest {
  decision: ApprovalDecisionAction
  approvedAmountCents?: number
  supervisorId: string
  comment: string
}

export interface ApprovalDecisionResult {
  approval: ApprovalTaskDto
  threadId: string
  threadStatus: ThreadStatus
  finalAnswer?: string | null
}

export interface MetricsSnapshot {
  llmMode?: string
  latencyMs?: number
  ttftMs?: number
  promptTokens?: number
  completionTokens?: number
  steps?: number
}

export interface PolicyGuardVerdict {
  decision: PolicyDecision
  ruleCode?: string
  policyVersion?: string
  reason?: string
  amountCents?: number
  approvedAmountCents?: number
}

export interface DecisionStamp {
  text: string
  tone: SemanticTone
}

export interface ChatMessageItem {
  id: string
  role: 'user' | 'agent'
  label: string
  text: string
  tone?: SemanticTone
  stamp?: DecisionStamp
  citations?: string[]
  streaming?: boolean
  meta?: string
}

export interface TraceItem {
  id: string
  kind:
    | 'node'
    | 'citation'
    | 'guard'
    | 'tool_call'
    | 'tool_result'
    | 'interrupt'
    | 'resumed'
    | 'cancelled'
    | 'error'
    | 'end'
  event: AgentStreamEvent
}

export type PlaybookKey = 'fast' | 'hitl' | 'deny'

export interface DemoPlaybook {
  id: PlaybookKey
  name: string
  tag: string
  orderId: string
  userId: string
  message: string
  summary: string
  tone: Exclude<SemanticTone, 'muted'>
}

export type LedgerTabKey = 'ledger' | 'refunds' | 'transactions' | 'wallets'

export const DEMO_PLAYBOOKS: DemoPlaybook[] = [
  {
    id: 'fast',
    name: '秒退剧本',
    tag: '≤ ¥50 秒退',
    orderId: 'ORD-A-001',
    userId: 'USR-2001',
    message: '申请退款 50 元，尺码不合适',
    summary: 'ORD-A-001 · ¥50 内合规秒退',
    tone: 'pass'
  },
  {
    id: 'hitl',
    name: '审批改额剧本',
    tag: '> ¥200 HITL',
    orderId: 'ORD-A-004',
    userId: 'USR-2004',
    message: '申请退款 300 元，质量问题',
    summary: 'ORD-A-004 · 超 ¥200 转主管审批',
    tone: 'hold'
  },
  {
    id: 'deny',
    name: '拒退拦截剧本',
    tag: '规则拦截',
    orderId: 'ORD-A-010',
    userId: 'USR-2010',
    message: '申请退款 45 元，不想要了',
    summary: 'ORD-A-010 · 不可退品类被拦截',
    tone: 'deny'
  }
]

export function toneForStatus(status?: string | null): SemanticTone {
  const value = String(status ?? '').toUpperCase()
  if (
    [
      'COMPLETED',
      'APPROVED',
      'MODIFIED_AND_APPROVED',
      'SUCCEEDED',
      'REFUNDED',
      'AUTO_APPROVED',
      'AUTO_APPROVE_FAST',
      'AUTO_APPROVE_AUDITED'
    ].includes(value)
  ) {
    return 'pass'
  }
  if (
    [
      'WAITING_APPROVAL',
      'PENDING',
      'PENDING_APPROVAL',
      'IN_PROGRESS',
      'PROCESSING',
      'REFUND_PENDING',
      'REQUIRE_HITL'
    ].includes(value)
  ) {
    return 'hold'
  }
  if (['DENIED', 'DENY', 'REJECTED', 'FAILED', 'ERROR'].includes(value)) {
    return 'deny'
  }
  return 'muted'
}

export function toneForDecision(decision?: string | null): SemanticTone {
  const value = String(decision ?? '').toUpperCase()
  if (value === 'DENY') return 'deny'
  if (value === 'REQUIRE_HITL') return 'hold'
  if (value === 'AUTO_APPROVE_FAST' || value === 'AUTO_APPROVE_AUDITED' || value === 'APPROVED') {
    return 'pass'
  }
  if (value.startsWith('AUTO')) return 'pass'
  return 'muted'
}

export function statusLabel(status?: string | null): string {
  const key = String(status ?? '').toUpperCase()
  const map: Record<string, string> = {
    COMPLETED: '已完成',
    WAITING_APPROVAL: '待人工审批',
    CANCELLED: '已取消',
    REJECTED: '已拒绝',
    FAILED: '处理异常',
    RUNNING: '运行中',
    APPROVED: '已批准',
    MODIFIED_AND_APPROVED: '改额批准',
    PENDING: '待审批'
  }
  return map[key] ?? (status ? String(status) : '未开始')
}

export function resolveDecisionStamp(params: {
  finalStatus: string | null
  decision: string | null
  resumed: boolean
}): DecisionStamp {
  const { finalStatus, decision, resumed } = params
  if (finalStatus === 'WAITING_APPROVAL') return { text: '待人工审批', tone: 'hold' }
  if (finalStatus === 'REJECTED') return { text: '已拒绝', tone: 'deny' }
  if (finalStatus === 'CANCELLED') return { text: '已取消', tone: 'muted' }
  if (finalStatus === 'FAILED') return { text: '处理异常', tone: 'deny' }
  if (decision === 'DENY') return { text: '已拒绝', tone: 'deny' }
  if (resumed) return { text: '已批准退款', tone: 'pass' }
  if (decision === 'AUTO_APPROVE_FAST') return { text: '秒退通过', tone: 'pass' }
  if (decision === 'AUTO_APPROVE_AUDITED') return { text: '审核通过', tone: 'pass' }
  if (decision === 'REQUIRE_HITL') return { text: '待人工审批', tone: 'hold' }
  return { text: '已完成', tone: 'pass' }
}

export function elTagTypeForTone(tone: SemanticTone): 'success' | 'warning' | 'danger' | 'info' {
  switch (tone) {
    case 'pass':
      return 'success'
    case 'hold':
      return 'warning'
    case 'deny':
      return 'danger'
    default:
      return 'info'
  }
}
