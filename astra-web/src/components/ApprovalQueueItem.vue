<script setup>
import { ref, watch } from 'vue'
import { approvalLabel, toolLabel } from '../approvalStatus.js'
import { chatHref } from '../sessionRoutes.js'

const props = defineProps({
  item: { type: Object, required: true },
  pending: { type: Boolean, required: true },
  disabled: { type: Boolean, required: true },
  submitting: { type: Boolean, required: true },
})
const emit = defineEmits(['answer'])
const note = ref('')
const time = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'short' })

function timestamp(value) {
  if (!value) return ''
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '' : time.format(date)
}

watch(() => props.item.revision, () => { note.value = '' })
</script>

<template>
  <article class="surface approval-item">
    <header class="timeline-card-heading">
      <div>
        <h2>{{ toolLabel(item.toolName) }}</h2>
        <p class="section-note">
          {{ [item.requesterName, item.requesterDeptName].filter(Boolean).join(' · ') }}
        </p>
      </div>
      <span class="state-pill" :data-decision="item.status">{{ approvalLabel(item.status) }}</span>
    </header>
    <p class="plain-text">{{ item.summary }}</p>
    <dl class="approval-dates">
      <div v-if="item.createdAt"><dt>申请时间</dt><dd>{{ timestamp(item.createdAt) }}</dd></div>
      <div v-if="item.expiresAt && (pending || item.status === 'EXPIRED')">
        <dt>{{ pending ? '审批截止' : '过期时间' }}</dt><dd>{{ timestamp(item.expiresAt) }}</dd>
      </div>
      <div v-if="item.answeredByName"><dt>审批人</dt><dd>{{ item.answeredByName }}</dd></div>
      <div v-if="item.answeredAt"><dt>处理时间</dt><dd>{{ timestamp(item.answeredAt) }}</dd></div>
    </dl>
    <a v-if="item.sessionKey" class="context-link" :href="chatHref(item)">查看关联对话</a>
    <p v-else class="section-note">原会话仅会话本人可查看。</p>
    <div v-if="pending" class="approval-actions">
      <label>
        <span>审批意见（选填）</span>
        <textarea v-model="note" rows="2" maxlength="512" :disabled="disabled"></textarea>
      </label>
      <div class="inline-controls">
        <button type="button" class="secondary-button" :disabled="disabled" @click="emit('answer', false, note)">驳回</button>
        <button type="button" class="primary-button" :disabled="disabled" @click="emit('answer', true, note)">同意</button>
        <span v-if="submitting" class="section-note" role="status">正在提交…</span>
      </div>
    </div>
  </article>
</template>
