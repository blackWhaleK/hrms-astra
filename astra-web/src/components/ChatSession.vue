<script setup>
import { computed, inject } from 'vue'
import { useConversation } from '../composables/useConversation.js'
import { traceHref } from '../sessionRoutes.js'
import { modelProviderKey, useModelLockNotice } from '../composables/useModelProvider.js'
import ModelSwitcher from './ModelSwitcher.vue'
import ChatTimeline from './ChatTimeline.vue'
import TodoPlan from './TodoPlan.vue'
import MessageComposer from './MessageComposer.vue'

const props = defineProps({
  sessionKey: { type: String, required: true },
  decisionId: { type: String, default: '' },
  rlzyId: { type: String, required: true },
  clientId: { type: String, required: true },
  agentNames: { type: Map, required: true },
  embedded: { type: Boolean, default: false },
})
const { summary, timeline, previews, runState, status, error, forbidden, loading, load, send, cancel, question, answer, answering, syncingDecision } =
  useConversation(props.rlzyId, props.sessionKey)
const plan = computed(() => timeline.value?.entries.findLast(entry => entry.kind === 'todoPlan'))
const stateLabel = computed(() => {
  if (question.value) return '等待你确认'
  if (syncingDecision.value) return '正在同步'
  return states[runState.value]
})
const mcp = computed(() => summary.value?.loopId === 'astra.mcp')
const modelNotice = useModelLockNotice(inject(modelProviderKey).selected, runState)
const states = { IDLE: '空闲', RUNNING: '运行中', PARKED: '等待审批' }
const connections = { connecting: '正在建立会话连接', reconnecting: '正在恢复会话连接' }
const agent = computed(() => props.agentNames.get(summary.value?.agentId) ?? summary.value?.agentId)
</script>

<template>
  <section v-if="timeline" class="surface chat-session" aria-label="当前会话">
    <header class="chat-session-header">
      <div>
        <h2>{{ summary.title }}</h2>
        <p v-if="agent" class="section-note">场景 · {{ agent }}</p>
      </div>
      <div class="inline-controls">
        <ModelSwitcher v-if="embedded && !mcp" />
        <span class="state-pill" :data-state="runState" role="status">{{ stateLabel }}</span>
        <a v-if="!embedded" class="context-link" :href="traceHref(sessionKey)">查看 Trace</a>
      </div>
    </header>
    <p v-if="modelNotice && !mcp" class="chat-connection section-note" role="status">{{ modelNotice }}</p>
    <p v-if="connections[status]" class="chat-connection section-note" role="status">{{ connections[status] }}</p>
    <p v-if="error" class="chat-connection form-error" role="alert">{{ error }}</p>
    <TodoPlan v-if="plan" :plan="plan" :run-state="runState" />
    <ChatTimeline :answer="answer" :answering="answering || syncingDecision" :timeline="timeline" :previews="previews" :rlzy-id="rlzyId" :decision-id="decisionId" />
    <p v-if="mcp" class="chat-connection section-note">MCP 写操作会话仅供查看，审批结果会自动更新。</p>
    <MessageComposer v-else :question="question" :answer="answer" :busy="answering || syncingDecision"
                     :rlzy-id="rlzyId" :run-state="runState" :client-id="clientId" :send="send" :cancel="cancel" />
  </section>
  <section v-else class="surface chat-empty" aria-label="会话加载状态">
    <p v-if="loading" role="status">正在加载会话…</p>
    <template v-else-if="error">
      <p class="form-error" role="alert">{{ error }}</p>
      <button v-if="!forbidden" type="button" class="secondary-button" @click="load">重试</button>
    </template>
  </section>
</template>
