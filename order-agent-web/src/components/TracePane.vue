<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'
import { ElTag } from 'element-plus'
import type {
  AgentStreamEvent,
  MetricsSnapshot,
  PolicyGuardVerdict,
  TraceItem
} from '../types/agent'
import { elTagTypeForTone, toneForDecision } from '../types/agent'
import { formatCentsLabel, formatYuanFromCents, truncateText } from '../utils/money'

const props = defineProps<{
  traces: TraceItem[]
  metrics: MetricsSnapshot | null
  guardVerdict: PolicyGuardVerdict | null
}>()

const bodyRef = ref<HTMLElement | null>(null)

watch(
  () => props.traces.length,
  async () => {
    await nextTick()
    const el = bodyRef.value
    if (!el) return
    if (el.scrollHeight - el.scrollTop - el.clientHeight < 180) {
      el.scrollTop = el.scrollHeight
    }
  }
)

function metaOf(event: AgentStreamEvent): Record<string, unknown> {
  return event.metadata ?? {}
}

function strMeta(event: AgentStreamEvent, ...keys: string[]): string {
  const meta = metaOf(event)
  for (const key of keys) {
    const val = meta[key]
    if (val !== undefined && val !== null && String(val).trim() !== '') {
      return String(val)
    }
  }
  return ''
}

function numMeta(event: AgentStreamEvent, ...keys: string[]): number | undefined {
  const meta = metaOf(event)
  for (const key of keys) {
    const val = meta[key]
    if (typeof val === 'number' && Number.isFinite(val)) {
      return val
    }
    if (typeof val === 'string' && val.trim() !== '' && Number.isFinite(Number(val))) {
      return Number(val)
    }
  }
  return undefined
}

function formatJson(value: unknown): string {
  try {
    return JSON.stringify(value ?? {}, null, 2)
  } catch {
    return String(value ?? '')
  }
}

function formatScore(score: number | undefined): string {
  if (score === undefined) return ''
  return score.toFixed(3)
}

function nodePhaseLabel(event: AgentStreamEvent): string {
  const phase = strMeta(event, 'phase')
  if (phase === 'enter') return '进入'
  if (phase === 'exit') return '完成'
  return phase || '步骤'
}

function toolResultMetaParts(event: AgentStreamEvent): string[] {
  const meta = metaOf(event)
  const parts: string[] = []
  if (meta.ok !== undefined) parts.push(`ok=${String(meta.ok)}`)
  if (meta.decision) parts.push(`decision=${String(meta.decision)}`)
  if (meta.rule_code || meta.ruleCode) {
    parts.push(`rule=${String(meta.rule_code ?? meta.ruleCode)}`)
  }
  if (meta.operation_id || meta.operationId) {
    parts.push(`op=${truncateText(meta.operation_id ?? meta.operationId, 18)}`)
  }
  if (meta.replayed) parts.push('replayed')
  return parts
}
</script>

<template>
  <section class="pane pane-trace" id="pane-trace" aria-label="运行轨迹">
    <div class="pane-head">
      <h2>运行轨迹</h2>
      <div v-if="metrics" class="metrics-bar" aria-live="polite">
        <span class="metric-chip">LLM {{ metrics.llmMode ?? '—' }}</span>
        <span class="metric-chip">延迟 {{ metrics.latencyMs ?? '—' }}ms</span>
        <span class="metric-chip">TTFT {{ metrics.ttftMs ?? '—' }}ms</span>
        <span class="metric-chip">
          tokens {{ metrics.promptTokens ?? 0 }}+{{ metrics.completionTokens ?? 0 }}
        </span>
        <span class="metric-chip">步数 {{ metrics.steps ?? '—' }}</span>
      </div>
    </div>

    <div ref="bodyRef" class="pane-body">
      <div class="trace-legend" aria-hidden="true">
        <span><i class="dot dot-node" />图节点 / ReAct 步骤</span>
        <span><i class="dot dot-citation" />RAG 政策引用</span>
        <span><i class="dot dot-guard" />PolicyGuard 守卫</span>
        <span><i class="dot dot-tool" />MCP 工具调用</span>
      </div>

      <article
        v-if="guardVerdict"
        class="guard-banner"
        :data-tone="toneForDecision(guardVerdict.decision)"
      >
        <div class="card-top">
          <span class="card-title">PolicyGuard 裁决结论</span>
          <ElTag
            size="small"
            effect="dark"
            :type="elTagTypeForTone(toneForDecision(guardVerdict.decision))"
            class="mono"
          >
            {{ guardVerdict.decision }}
          </ElTag>
        </div>
        <p v-if="guardVerdict.reason" class="card-sub">{{ guardVerdict.reason }}</p>
        <div class="card-meta">
          <span v-if="guardVerdict.ruleCode">规则 {{ guardVerdict.ruleCode }}</span>
          <span v-if="guardVerdict.policyVersion">政策 {{ guardVerdict.policyVersion }}</span>
          <span v-if="guardVerdict.amountCents !== undefined" class="amount-inline">
            申请
            <strong>{{ formatYuanFromCents(guardVerdict.amountCents) }}</strong>
            <small>{{ formatCentsLabel(guardVerdict.amountCents) }}</small>
          </span>
          <span
            v-if="
              guardVerdict.approvedAmountCents !== undefined &&
              guardVerdict.approvedAmountCents !== guardVerdict.amountCents
            "
            class="amount-inline"
          >
            建议通过
            <strong>{{ formatYuanFromCents(guardVerdict.approvedAmountCents) }}</strong>
            <small>{{ formatCentsLabel(guardVerdict.approvedAmountCents) }}</small>
          </span>
        </div>
      </article>

      <p v-if="!traces.length" class="empty-box">
        运行开始后，这里会按时间线实时呈现 Graph 节点 / ReAct 步骤、RAG 政策引用、PolicyGuard 规则守卫与 MCP 读写调用。
      </p>

      <ol v-else class="trace-timeline">
        <li
          v-for="item in traces"
          :key="item.id"
          class="trace-item"
          :data-kind="item.kind"
        >
          <!-- Graph node / ReAct step -->
          <div
            v-if="item.kind === 'node'"
            :class="['trace-node-pill', { 'is-enter': strMeta(item.event, 'phase') === 'enter' }]"
          >
            <span>{{ item.event.node || 'step' }}</span>
            <ElTag size="small" effect="plain" type="info">{{ nodePhaseLabel(item.event) }}</ElTag>
            <span v-if="strMeta(item.event, 'intent')" class="muted">
              intent={{ strMeta(item.event, 'intent') }}
            </span>
            <ElTag v-if="metaOf(item.event).resumed" size="small" type="success" effect="light">
              resumed
            </ElTag>
          </div>

          <!-- RAG Policy Citation -->
          <article v-else-if="item.kind === 'citation'" class="trace-card citation">
            <div class="card-top">
              <div style="display: flex; align-items: center; gap: 6px; flex-wrap: wrap">
                <ElTag size="small" type="primary" effect="light" class="mono">
                  {{ strMeta(item.event, 'clauseId', 'clause_id') || 'clause' }}
                </ElTag>
                <span class="card-title">{{ strMeta(item.event, 'title') || '政策条款' }}</span>
              </div>
              <ElTag
                v-if="strMeta(item.event, 'effectiveDate', 'effective_date')"
                size="small"
                type="info"
                effect="plain"
                class="mono"
              >
                生效 {{ strMeta(item.event, 'effectiveDate', 'effective_date') }}
              </ElTag>
            </div>
            <p class="card-sub">
              {{ item.event.content || strMeta(item.event, 'contentSnippet', 'content_snippet') }}
            </p>
            <div class="card-meta">
              <span v-if="strMeta(item.event, 'retrievalMode', 'retrieval_mode')">
                {{ strMeta(item.event, 'retrievalMode', 'retrieval_mode') }}
              </span>
              <span v-if="strMeta(item.event, 'policyVersion', 'policy_version')">
                版本 {{ strMeta(item.event, 'policyVersion', 'policy_version') }}
              </span>
              <span v-if="numMeta(item.event, 'score') !== undefined">
                score {{ formatScore(numMeta(item.event, 'score')) }}
              </span>
            </div>
          </article>

          <!-- PolicyGuard Verdict -->
          <article v-else-if="item.kind === 'guard'" class="trace-card guard">
            <div class="card-top">
              <span class="card-title">PolicyGuard 规则守卫</span>
              <ElTag
                size="small"
                effect="light"
                :type="elTagTypeForTone(toneForDecision(strMeta(item.event, 'decision')))"
                class="mono"
              >
                {{ strMeta(item.event, 'decision') || 'UNKNOWN' }}
              </ElTag>
            </div>
            <p v-if="strMeta(item.event, 'reason')" class="card-sub">
              {{ strMeta(item.event, 'reason') }}
            </p>
            <div class="card-meta">
              <span v-if="strMeta(item.event, 'rule_code', 'ruleCode')">
                规则 {{ strMeta(item.event, 'rule_code', 'ruleCode') }}
              </span>
              <span v-if="strMeta(item.event, 'policy_version', 'policyVersion')">
                政策 {{ strMeta(item.event, 'policy_version', 'policyVersion') }}
              </span>
              <span class="amount-inline">
                申请
                <strong>
                  {{ formatYuanFromCents(numMeta(item.event, 'amount_cents', 'amountCents')) }}
                </strong>
                <small>
                  {{ formatCentsLabel(numMeta(item.event, 'amount_cents', 'amountCents')) }}
                </small>
              </span>
              <span
                v-if="
                  numMeta(item.event, 'approved_amount_cents', 'approvedAmountCents') !== undefined &&
                  numMeta(item.event, 'approved_amount_cents', 'approvedAmountCents') !==
                    numMeta(item.event, 'amount_cents', 'amountCents')
                "
                class="amount-inline"
              >
                通过
                <strong>
                  {{
                    formatYuanFromCents(
                      numMeta(item.event, 'approved_amount_cents', 'approvedAmountCents')
                    )
                  }}
                </strong>
                <small>
                  {{
                    formatCentsLabel(
                      numMeta(item.event, 'approved_amount_cents', 'approvedAmountCents')
                    )
                  }}
                </small>
              </span>
            </div>
          </article>

          <!-- MCP tool_call / tool_result -->
          <div
            v-else-if="item.kind === 'tool_call' || item.kind === 'tool_result'"
            class="tool-box"
          >
            <div class="tool-head">
              <span class="tool-arrow">{{ item.kind === 'tool_call' ? '→' : '←' }}</span>
              <span class="tool-name">{{ strMeta(item.event, 'name') || 'tool' }}</span>
              <template v-if="item.kind === 'tool_call'">
                <ElTag size="small" effect="plain" type="warning">调用请求</ElTag>
              </template>
              <template v-else>
                <ElTag
                  v-for="part in toolResultMetaParts(item.event)"
                  :key="part"
                  size="small"
                  effect="plain"
                  :type="part === 'ok=false' ? 'danger' : part === 'ok=true' ? 'success' : 'info'"
                  class="mono"
                >
                  {{ part }}
                </ElTag>
              </template>
            </div>
            <details v-if="item.kind === 'tool_call'" class="tool-details">
              <summary>查看工具入参 JSON</summary>
              <pre>{{ formatJson(metaOf(item.event).args) }}</pre>
            </details>
            <p v-else-if="item.event.content" class="card-sub">
              {{ truncateText(item.event.content, 160) }}
            </p>
          </div>

          <!-- HITL Interrupt -->
          <article v-else-if="item.kind === 'interrupt'" class="trace-card interrupt">
            <div class="card-top">
              <span class="card-title">触发人工审批中断（HITL）</span>
              <ElTag size="small" type="warning" effect="dark" class="mono">HITL</ElTag>
            </div>
            <div class="card-meta">
              <span v-if="strMeta(item.event, 'approval_id', 'approvalId')">
                审批单 {{ strMeta(item.event, 'approval_id', 'approvalId') }}
              </span>
              <span v-if="strMeta(item.event, 'rule_code', 'ruleCode')">
                {{ strMeta(item.event, 'rule_code', 'ruleCode') }}
              </span>
              <span class="amount-inline">
                <strong>
                  {{ formatYuanFromCents(numMeta(item.event, 'amount_cents', 'amountCents')) }}
                </strong>
                <small>
                  {{ formatCentsLabel(numMeta(item.event, 'amount_cents', 'amountCents')) }}
                </small>
              </span>
            </div>
            <p class="card-sub">
              请在右侧「HITL 审批队列」批准、改额或拒绝，会话将在原 thread 检查点继续执行。
            </p>
          </article>

          <!-- Resumed / Cancelled / Error -->
          <article
            v-else-if="
              item.kind === 'resumed' || item.kind === 'cancelled' || item.kind === 'error'
            "
            :class="['trace-card', item.kind]"
          >
            <div class="card-top">
              <span class="card-title">
                {{
                  item.kind === 'resumed'
                    ? '审批完成 · 会话续跑'
                    : item.kind === 'cancelled'
                      ? '运行已取消'
                      : '运行异常'
                }}
              </span>
              <ElTag
                v-if="strMeta(item.event, 'approval_id', 'approvalId')"
                size="small"
                type="info"
                effect="plain"
                class="mono"
              >
                {{ strMeta(item.event, 'approval_id', 'approvalId') }}
              </ElTag>
            </div>
            <p v-if="item.event.content" class="card-sub">{{ item.event.content }}</p>
          </article>

          <!-- End footer -->
          <div v-else class="card-meta">
            会话 {{ item.event.threadId || '—' }} · {{ item.event.content || 'COMPLETED' }}
          </div>
        </li>
      </ol>
    </div>
  </section>
</template>
