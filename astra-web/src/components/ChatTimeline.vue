<script setup>
import { computed, ref, shallowRef, watch } from 'vue'
import { approvalLabel, toolLabel } from '../approvalStatus.js'
import { timelineRows } from '../timelineRows.js'
import QuestionCard from './QuestionCard.vue'
import FileArtifact from './FileArtifact.vue'
import UiView from './UiView.vue'
import MarkdownText from './MarkdownText.vue'
import PolicyDrawer from './PolicyDrawer.vue'
import SecurePayslip from './SecurePayslip.vue'

const props = defineProps({
  answer: Function,
  answering: Boolean,
  timeline: { type: Object, required: true },
  previews: { type: Map, required: true },
  rlzyId: { type: String, required: true },
  decisionId: { type: String, default: '' },
})
const viewport = ref(null)
const drawer = ref(null)
const citations = shallowRef([])
const rows = computed(() => timelineRows(props.timeline, props.previews))
let follow = true
let focusedDecision = ''

function trackScroll() {
  const view = viewport.value
  follow = view.scrollHeight - view.clientHeight - view.scrollTop < 100
}

function showCitations(value) {
  citations.value = value
  drawer.value.openDrawer()
}

function focusApproval() {
  if (!props.decisionId || props.decisionId === focusedDecision) return false
  const target = document.getElementById('chat-approval-' + props.decisionId)
  if (!target) return false
  focusedDecision = props.decisionId
  follow = false
  target.focus({ preventScroll: true })
  target.scrollIntoView({ block: 'nearest' })
  return true
}

watch([rows, viewport, () => props.decisionId], () => {
  if (!props.decisionId) focusedDecision = ''
  if (!focusApproval() && follow && viewport.value) viewport.value.scrollTop = viewport.value.scrollHeight
}, { flush: 'post' })
</script>

<template>
  <div ref="viewport" class="chat-timeline" aria-label="对话时间轴" @scroll.passive="trackScroll">
    <p v-if="!rows.length" class="section-note timeline-empty">发送一条消息开始对话。</p>
    <template v-for="row in rows" :key="row.kind + '-' + row.position.seq">
      <article v-if="row.kind === 'message'" class="chat-message" :data-role="row.role">
        <h3>{{ row.role === 'USER' ? '你' : '助手' }}</h3>
        <MarkdownText v-if="row.role === 'ASSISTANT'" :text="row.text" />
        <p v-else class="plain-text">{{ row.text }}</p>
      </article>
      <p v-else-if="row.kind === 'modelNotice'" class="revision-notice" role="status">{{ row.text }}</p>
      <p v-else-if="row.kind === 'revisionChange'" class="revision-notice">
        已自动切换至场景配置 v{{ row.toRevision }}
      </p>
      <div v-else-if="row.kind === 'toolProgress'" class="timeline-card tool-card">
        <details>
          <summary>
            <strong>{{ toolLabel(row.toolName) }}</strong>
            <span class="section-note">{{ row.status === 'STARTED' ? '处理中' : '已返回' }}</span>
          </summary>
          <p v-if="row.summaryText" class="plain-text">{{ row.summaryText }}</p>
          <p v-else class="section-note">{{ row.status === 'STARTED' ? '等待工具返回。' : '结果无可展开摘要。' }}</p>
        </details>
        <button
          v-if="row.citations?.length" type="button" class="secondary-button"
          @click="showCitations(row.citations)"
        >制度出处（{{ row.citations.length }}）</button>
      </div>
      <article
        v-else-if="row.kind === 'approval'" :id="'chat-approval-' + row.decisionId" tabindex="-1"
        class="timeline-card chat-approval" :class="{ 'focused-approval': row.decisionId === decisionId }"
      >
        <div class="timeline-card-heading">
          <h3>{{ toolLabel(row.toolName) }}</h3>
          <span class="state-pill" :data-decision="row.status">{{ approvalLabel(row.status) }}</span>
        </div>
        <p class="plain-text">{{ row.summary }}</p>
      </article>
      <QuestionCard v-else-if="row.kind === 'questionCard'" :card="row" :answer="answer" :busy="answering" />
      <UiView v-else-if="row.kind === 'uiView'" :view="row" />
      <FileArtifact v-else-if="row.kind === 'fileArtifact'" :file="row" />
      <SecurePayslip
        v-else-if="row.kind === 'secureCard'"
        :session-key="timeline.sessionKey" :rlzy-id="rlzyId" :seq="row.position.seq"
      />
    </template>
  </div>
  <PolicyDrawer ref="drawer" :citations="citations" @close="citations = []" />
</template>
