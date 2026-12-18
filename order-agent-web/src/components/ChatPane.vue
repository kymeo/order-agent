<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'
import { ElButton, ElInput, ElTag } from 'element-plus'
import { CircleClose, Promotion } from '@element-plus/icons-vue'
import type { AgentMode, ChatMessageItem, DemoPlaybook } from '../types/agent'
import { DEMO_PLAYBOOKS, elTagTypeForTone } from '../types/agent'

const props = defineProps<{
  orderId: string
  userId: string
  message: string
  mode: AgentMode
  running: boolean
  canCancel: boolean
  messages: ChatMessageItem[]
}>()

const emit = defineEmits<{
  (e: 'update:orderId', value: string): void
  (e: 'update:userId', value: string): void
  (e: 'update:message', value: string): void
  (e: 'run-playbook', playbook: DemoPlaybook): void
  (e: 'submit'): void
  (e: 'cancel'): void
}>()

const bodyRef = ref<HTMLElement | null>(null)

watch(
  () => props.messages.map((m) => `${m.id}:${m.text.length}:${m.stamp?.text ?? ''}`).join('|'),
  async () => {
    await nextTick()
    if (bodyRef.value) {
      bodyRef.value.scrollTop = bodyRef.value.scrollHeight
    }
  }
)

function onFormSubmit(event: Event): void {
  event.preventDefault()
  emit('submit')
}
</script>

<template>
  <section class="pane pane-dialog" id="pane-dialog" aria-label="对话与剧本">
    <div class="pane-head">
      <h2>对话与剧本</h2>
      <span class="pane-hint">当前模式：<strong class="mono">{{ mode }}</strong></span>
    </div>

    <div ref="bodyRef" class="pane-body">
      <div class="playbooks" role="group" aria-label="演示剧本">
        <button
          v-for="playbook in DEMO_PLAYBOOKS"
          :key="playbook.id"
          type="button"
          class="playbook-btn"
          :data-script="playbook.id"
          :data-tone="playbook.tone"
          :disabled="running"
          @click="emit('run-playbook', playbook)"
        >
          <span class="playbook-top">
            <span class="playbook-name">{{ playbook.name }}</span>
            <ElTag size="small" effect="light" :type="elTagTypeForTone(playbook.tone)" class="mono">
              {{ playbook.tag }}
            </ElTag>
          </span>
          <span class="playbook-meta">{{ playbook.summary }}</span>
        </button>
      </div>

      <form class="composer-card" autocomplete="off" @submit="onFormSubmit">
        <div class="composer-grid">
          <div>
            <label class="field-label" for="input-order-id">订单号</label>
            <ElInput
              id="input-order-id"
              :model-value="orderId"
              size="small"
              placeholder="ORD-A-001"
              :disabled="running"
              @update:model-value="emit('update:orderId', $event)"
            />
          </div>
          <div>
            <label class="field-label" for="input-user-id">用户 ID</label>
            <ElInput
              id="input-user-id"
              :model-value="userId"
              size="small"
              placeholder="USR-2001"
              :disabled="running"
              @update:model-value="emit('update:userId', $event)"
            />
          </div>
        </div>

        <div>
          <label class="field-label" for="input-message">申请内容</label>
          <ElInput
            id="input-message"
            :model-value="message"
            type="textarea"
            :rows="2"
            resize="vertical"
            placeholder="例：申请退款 50 元，尺码不合适"
            :disabled="running"
            @update:model-value="emit('update:message', $event)"
          />
        </div>

        <div class="composer-actions">
          <ElButton
            type="primary"
            native-type="submit"
            size="small"
            :loading="running"
            :icon="Promotion"
          >
            {{ running ? '处理中…' : '发送申请' }}
          </ElButton>
          <ElButton
            type="danger"
            plain
            size="small"
            :disabled="!canCancel"
            :icon="CircleClose"
            @click="emit('cancel')"
          >
            取消运行
          </ElButton>
        </div>
      </form>

      <div class="chat-log" aria-live="polite">
        <p v-if="!messages.length" class="empty-box">
          选择一个演示剧本，或填写订单号与申请内容开始售后理赔流。
        </p>

        <template v-for="item in messages" :key="item.id">
          <div v-if="item.role === 'user'" class="chat-user">
            <div class="eyebrow">
              <span>{{ item.label }}</span>
              <span v-if="item.meta">{{ item.meta }}</span>
            </div>
            <p class="chat-text">{{ item.text }}</p>
          </div>

          <article
            v-else
            class="agent-card"
            :data-tone="item.tone || 'muted'"
          >
            <span
              v-if="item.stamp"
              :class="['stamp', item.stamp.tone]"
              aria-label="裁决印章"
            >
              {{ item.stamp.text }}
            </span>

            <div class="eyebrow">
              <span>{{ item.label }}</span>
              <span v-if="item.streaming" class="streaming-dot" title="实时流式输出中" />
            </div>

            <p class="chat-text">{{ item.text || (item.streaming ? '正在生成回复…' : '') }}</p>

            <div v-if="item.citations && item.citations.length" class="cite-chips">
              <ElTag
                v-for="clauseId in item.citations"
                :key="clauseId"
                size="small"
                effect="plain"
                type="info"
                class="mono"
              >
                [{{ clauseId }}]
              </ElTag>
            </div>
          </article>
        </template>
      </div>
    </div>
  </section>
</template>
