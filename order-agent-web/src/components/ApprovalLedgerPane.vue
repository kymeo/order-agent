<script setup lang="ts">
import { reactive, ref } from 'vue'
import {
  ElBadge,
  ElButton,
  ElDescriptions,
  ElDescriptionsItem,
  ElInput,
  ElMessage,
  ElRadioButton,
  ElRadioGroup,
  ElTable,
  ElTableColumn,
  ElTabPane,
  ElTabs,
  ElTag
} from 'element-plus'
import { Check, Close, EditPen, Refresh } from '@element-plus/icons-vue'
import type {
  AgentStreamEvent,
  ApprovalDecisionAction,
  ApprovalTaskDto,
  LedgerTabKey,
  ThreadView
} from '../types/agent'
import { elTagTypeForTone, statusLabel, toneForStatus } from '../types/agent'
import {
  formatCentsLabel,
  formatTimestamp,
  formatYuanFromCents,
  parseYuanToCents,
  truncateText
} from '../utils/money'

interface LedgerColumnSpec {
  key: string
  label: string
  type?: 'id' | 'money' | 'status' | 'time' | 'text'
  minWidth?: number
}

const LEDGER_COLUMNS: Record<LedgerTabKey, LedgerColumnSpec[]> = {
  ledger: [
    { key: 'action', label: '动作', minWidth: 110 },
    { key: 'order_id', label: '订单', type: 'id', minWidth: 96 },
    { key: 'status', label: '状态', type: 'status', minWidth: 96 },
    { key: 'operation_id', label: 'operation_id', type: 'id', minWidth: 120 },
    { key: 'created_at', label: '时间', type: 'time', minWidth: 120 }
  ],
  refunds: [
    { key: 'refund_id', label: '退款单', type: 'id', minWidth: 110 },
    { key: 'order_id', label: '订单', type: 'id', minWidth: 96 },
    { key: 'amount_cents', label: '金额', type: 'money', minWidth: 88 },
    { key: 'status', label: '状态', type: 'status', minWidth: 100 },
    { key: 'approval_id', label: '审批单', type: 'id', minWidth: 110 }
  ],
  transactions: [
    { key: 'txn_id', label: '流水', type: 'id', minWidth: 110 },
    { key: 'refund_id', label: '退款单', type: 'id', minWidth: 110 },
    { key: 'amount_cents', label: '金额', type: 'money', minWidth: 88 },
    { key: 'status', label: '状态', type: 'status', minWidth: 96 },
    { key: 'attempts', label: '次数', minWidth: 56 }
  ],
  wallets: [
    { key: 'user_id', label: '用户', minWidth: 96 },
    { key: 'balance_cents', label: '余额', type: 'money', minWidth: 96 },
    { key: 'updated_at', label: '时间', type: 'time', minWidth: 120 }
  ]
}

defineProps<{
  approvals: ApprovalTaskDto[]
  approvalsError: string | null
  decidingIds: Record<string, boolean>
  threadState: ThreadView | null
  threadEvents: AgentStreamEvent[]
  ledgerTab: LedgerTabKey
  ledgerRows: Record<string, unknown>[]
  ledgerError: string | null
  adminBase: string
}>()

const emit = defineEmits<{
  (e: 'refresh-all'): void
  (e: 'sync-thread'): void
  (e: 'update:ledgerTab', value: LedgerTabKey): void
  (
    e: 'decide',
    payload: {
      approvalId: string
      decision: ApprovalDecisionAction
      approvedAmountCents?: number
    }
  ): void
}>()

const activeRightTab = ref<'approvals' | 'ledger'>('approvals')
const modifyAmounts = reactive<Record<string, string>>({})

function onSelectLedger(value: string | number | boolean | undefined): void {
  if (
    value === 'ledger' ||
    value === 'refunds' ||
    value === 'transactions' ||
    value === 'wallets'
  ) {
    emit('update:ledgerTab', value)
  }
}

function triggerDecision(approval: ApprovalTaskDto, decision: ApprovalDecisionAction): void {
  if (decision === 'MODIFY') {
    const raw = modifyAmounts[approval.approvalId] ?? ''
    const cents = parseYuanToCents(raw)
    if (cents === null) {
      ElMessage.error('改额请输入正的金额（元），最多保留两位小数')
      return
    }
    if (cents > approval.requestedAmountCents) {
      ElMessage.error(
        `改额不能超过申请金额 ${formatYuanFromCents(approval.requestedAmountCents)}`
      )
      return
    }
    emit('decide', {
      approvalId: approval.approvalId,
      decision: 'MODIFY',
      approvedAmountCents: cents
    })
    return
  }

  emit('decide', {
    approvalId: approval.approvalId,
    decision
  })
}

function cellText(row: Record<string, unknown>, col: LedgerColumnSpec): string {
  const val = row[col.key]
  if (val === null || val === undefined || val === '') return '—'
  if (col.type === 'money') return formatYuanFromCents(val as number | string)
  if (col.type === 'time') return formatTimestamp(String(val))
  if (col.type === 'id') return truncateText(val, 16)
  return String(val)
}
</script>

<template>
  <section class="pane pane-ledger" id="pane-ledger" aria-label="审批与账本">
    <div class="pane-head">
      <h2>审批与账本</h2>
      <ElButton size="small" :icon="Refresh" @click="emit('refresh-all')">刷新</ElButton>
    </div>

    <div class="pane-body" style="display: flex; flex-direction: column">
      <ElTabs v-model="activeRightTab" class="right-tabs">
        <!-- Tab 1: HITL Approval Queue -->
        <ElTabPane name="approvals">
          <template #label>
            <span style="display: inline-flex; align-items: center; gap: 6px">
              <span>HITL 审批队列</span>
              <ElBadge
                :value="approvals.length"
                :type="approvals.length > 0 ? 'warning' : 'info'"
                :show-zero="true"
              />
            </span>
          </template>

          <p v-if="approvalsError" class="empty-box">
            无法读取审批队列：{{ approvalsError }}
          </p>

          <p v-else-if="!approvals.length" class="empty-box">
            当前没有待审批的退款申请（每 5 秒自动轮询）。
          </p>

          <div v-else class="approval-list">
            <article
              v-for="approval in approvals"
              :key="approval.approvalId"
              class="approval-card"
            >
              <div class="card-top">
                <span class="card-title mono">{{ approval.approvalId }}</span>
                <ElTag size="small" type="warning" effect="light" class="mono">
                  {{ approval.status || 'PENDING' }}
                </ElTag>
              </div>

              <div class="approval-amount-row">
                <span class="mono">{{ approval.orderId }}</span>
                <span class="muted">申请退款</span>
                <span class="amount-inline">
                  <strong>{{ formatYuanFromCents(approval.requestedAmountCents) }}</strong>
                  <small>{{ formatCentsLabel(approval.requestedAmountCents) }}</small>
                </span>
              </div>

              <p class="card-sub">
                {{ [approval.ruleCode, approval.reason].filter(Boolean).join(' · ') || '超自动退款阈值，需主管审核' }}
              </p>

              <div class="card-meta">
                <span>thread {{ approval.threadId }}</span>
                <span>·</span>
                <span>ticket {{ approval.ticketId }}</span>
              </div>

              <div class="approval-actions">
                <ElButton
                  type="success"
                  size="small"
                  :icon="Check"
                  :loading="Boolean(decidingIds[approval.approvalId])"
                  :disabled="Boolean(decidingIds[approval.approvalId])"
                  @click="triggerDecision(approval, 'APPROVE')"
                >
                  批准
                </ElButton>

                <div class="modify-inline">
                  <ElInput
                    v-model="modifyAmounts[approval.approvalId]"
                    size="small"
                    placeholder="改额（元）"
                    style="width: 96px"
                    :disabled="Boolean(decidingIds[approval.approvalId])"
                  />
                  <ElButton
                    type="primary"
                    plain
                    size="small"
                    :icon="EditPen"
                    :disabled="Boolean(decidingIds[approval.approvalId])"
                    @click="triggerDecision(approval, 'MODIFY')"
                  >
                    改额批准
                  </ElButton>
                </div>

                <ElButton
                  type="danger"
                  plain
                  size="small"
                  :icon="Close"
                  :disabled="Boolean(decidingIds[approval.approvalId])"
                  @click="triggerDecision(approval, 'REJECT')"
                >
                  拒绝
                </ElButton>
              </div>
            </article>
          </div>
        </ElTabPane>

        <!-- Tab 2: Ledger & Thread Checkpoint State -->
        <ElTabPane name="ledger" label="账本与线程状态">
          <div class="section-bar">
            <span>线程检查点状态</span>
            <ElButton
              v-if="threadState"
              size="small"
              link
              type="primary"
              :icon="Refresh"
              @click="emit('sync-thread')"
            >
              同步事件
            </ElButton>
          </div>

          <p v-if="!threadState" class="empty-box">
            尚未关联会话线程。运行剧本或点击审批后将显示检查点状态与持久化事件摘要。
          </p>

          <template v-else>
            <ElDescriptions :column="2" size="small" border>
              <ElDescriptionsItem label="Thread">
                <span class="mono">{{ threadState.threadId }}</span>
              </ElDescriptionsItem>
              <ElDescriptionsItem label="状态">
                <ElTag
                  size="small"
                  :type="elTagTypeForTone(toneForStatus(threadState.status))"
                  class="mono"
                >
                  {{ statusLabel(threadState.status) }}
                </ElTag>
              </ElDescriptionsItem>
              <ElDescriptionsItem label="订单">
                <span class="mono">{{ threadState.orderId || '—' }}</span>
              </ElDescriptionsItem>
              <ElDescriptionsItem label="店铺">
                <span class="mono">{{ threadState.shopId || '—' }}</span>
              </ElDescriptionsItem>
              <ElDescriptionsItem label="工单">
                <span class="mono">{{ threadState.ticketId || '—' }}</span>
              </ElDescriptionsItem>
              <ElDescriptionsItem label="审批单">
                <span class="mono">{{ threadState.approvalId || '—' }}</span>
              </ElDescriptionsItem>
            </ElDescriptions>

            <div v-if="threadEvents.length" class="event-compact-list">
              <div
                v-for="(ev, idx) in threadEvents"
                :key="`${ev.type}-${ev.timestamp ?? idx}-${idx}`"
                class="event-compact-row"
              >
                <span>
                  <strong>{{ ev.type }}</strong>
                  <span v-if="ev.node"> · {{ ev.node }}</span>
                </span>
                <span class="muted">{{ formatTimestamp(ev.timestamp) }}</span>
              </div>
            </div>
          </template>

          <div class="section-bar">
            <span>业务账本与资金</span>
            <span class="mono muted" style="font-size: 11px">{{ adminBase }}</span>
          </div>

          <div style="margin-bottom: 10px">
            <ElRadioGroup
              :model-value="ledgerTab"
              size="small"
              @update:model-value="onSelectLedger"
            >
              <ElRadioButton value="ledger">账本</ElRadioButton>
              <ElRadioButton value="refunds">退款单</ElRadioButton>
              <ElRadioButton value="transactions">流水</ElRadioButton>
              <ElRadioButton value="wallets">钱包</ElRadioButton>
            </ElRadioGroup>
          </div>

          <p v-if="ledgerError" class="empty-box">
            无法读取账本（{{ adminBase }}）：{{ ledgerError }}
          </p>

          <p v-else-if="!ledgerRows.length" class="empty-box">
            还没有记录。完成一笔退款或审批后再刷新。
          </p>

          <ElTable
            v-else
            :data="ledgerRows"
            size="small"
            border
            stripe
            style="width: 100%"
            max-height="360"
          >
            <ElTableColumn
              v-for="col in LEDGER_COLUMNS[ledgerTab]"
              :key="col.key"
              :prop="col.key"
              :label="col.label"
              :min-width="col.minWidth ?? 90"
              show-overflow-tooltip
            >
              <template #default="{ row }">
                <ElTag
                  v-if="col.type === 'status' && row[col.key]"
                  size="small"
                  effect="plain"
                  :type="elTagTypeForTone(toneForStatus(String(row[col.key])))"
                  class="mono"
                >
                  {{ row[col.key] }}
                </ElTag>
                <span v-else class="mono">{{ cellText(row, col) }}</span>
              </template>
            </ElTableColumn>
          </ElTable>
        </ElTabPane>
      </ElTabs>
    </div>
  </section>
</template>
