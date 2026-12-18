<script setup lang="ts">
import { computed } from 'vue'
import { ElButton, ElRadioButton, ElRadioGroup, ElTag, ElTooltip } from 'element-plus'
import { RefreshRight } from '@element-plus/icons-vue'
import type { AgentMode, AppConfigResponse, SemanticTone } from '../types/agent'
import { elTagTypeForTone } from '../types/agent'

const props = defineProps<{
  config: AppConfigResponse | null
  configError: boolean
  mode: AgentMode
  threadId: string | null
  threadLabel: string
  threadTone: SemanticTone
  running: boolean
  resetting: boolean
}>()

const emit = defineEmits<{
  (e: 'update:mode', value: AgentMode): void
  (e: 'reset'): void
}>()

const llmModeText = computed(() => {
  if (props.configError) return 'unavailable'
  return props.config?.llmMode ?? 'loading…'
})

const llmTagType = computed<'success' | 'warning' | 'danger' | 'info'>(() => {
  if (props.configError) return 'danger'
  if (!props.config) return 'info'
  return props.config.llmMode === 'real' ? 'success' : 'warning'
})

const modelText = computed(() => props.config?.model || '—')

const businessDateText = computed(() => props.config?.businessDate || '2026-12-16')

const threadTooltip = computed(() =>
  props.threadId ? `当前线程 ID：${props.threadId}` : '尚未启动会话线程'
)

function onModeChange(value: string | number | boolean | undefined): void {
  if (value === 'graph' || value === 'react') {
    emit('update:mode', value)
  }
}
</script>

<template>
  <header class="topbar">
    <div class="brand">
      <span class="brand-mark" aria-hidden="true">退</span>
      <div class="brand-text">
        <h1>售后理赔台 · Order Agent</h1>
        <p>订单售后与退款 Agent · 每一分钱都有据可查</p>
      </div>
    </div>

    <div class="topbar-controls">
      <div class="config-strip" aria-label="系统运行配置">
        <ElTooltip :content="`LLM 模式：${llmModeText}`" placement="bottom">
          <ElTag size="small" effect="dark" :type="llmTagType" class="mono">
            LLM: {{ llmModeText }}
          </ElTag>
        </ElTooltip>
        <span class="config-sep">|</span>
        <ElTooltip content="当前配置推理模型" placement="bottom">
          <span class="config-pill">{{ modelText }}</span>
        </ElTooltip>
        <span class="config-sep">|</span>
        <ElTooltip content="售后规则与政策生效评估业务基准日" placement="bottom">
          <span class="config-pill">业务日 {{ businessDateText }}</span>
        </ElTooltip>
      </div>

      <ElRadioGroup
        :model-value="mode"
        size="small"
        class="mode-switch"
        :disabled="running"
        aria-label="执行编排模式"
        @update:model-value="onModeChange"
      >
        <ElRadioButton value="graph">Graph 状态图</ElRadioButton>
        <ElRadioButton value="react">ReAct 工具环</ElRadioButton>
      </ElRadioGroup>

      <ElTooltip :content="threadTooltip" placement="bottom">
        <ElTag size="small" effect="plain" :type="elTagTypeForTone(threadTone)" class="mono">
          {{ threadLabel }}
        </ElTag>
      </ElTooltip>

      <ElButton
        size="small"
        :loading="resetting"
        :disabled="running"
        :icon="RefreshRight"
        @click="emit('reset')"
      >
        重置演示数据
      </ElButton>
    </div>
  </header>
</template>
