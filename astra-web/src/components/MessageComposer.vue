<script setup>
import { computed, inject, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { modelProviderKey } from '../composables/useModelProvider.js'
import { newCommandId } from '../commandId.js'
import FileUpload from './FileUpload.vue'
import { messageKinds } from '../conversation.js'

const props = defineProps({
  question: Object,
  busy: Boolean,
  answer: Function,
  rlzyId: { type: String, required: true },
  runState: { type: String, required: true },
  clientId: { type: String, required: true },
  send: { type: Function, required: true },
  cancel: { type: Function, required: true },
})
const { withProvider } = inject(modelProviderKey)
const labels = {
  PROMPT: '发送',
  STEER: '补充说明',
  FOLLOW_UP: '排队下一问',
}
const confirmations = {
  PROMPT: '消息已提交。',
  STEER: '补充说明已入队，将在步骤边界处理。',
  FOLLOW_UP: '已排队，将在下一回合处理。',
}
const attachments = ref([])
const uploading = ref(false)
const draft = ref('')
const kind = ref('')
const sending = ref(false)
const cancelling = ref(false)
const pending = shallowRef(null)
const feedback = ref('')
const error = ref('')
const kinds = computed(() => props.question ? [] : messageKinds(props.runState))
const locked = computed(() => sending.value || props.busy)
const canSend = computed(() => {
  if (locked.value || uploading.value) return false
  if (props.question) return !!draft.value.trim()
  return !!pending.value || !!selectedKind.value && (!!draft.value.trim() || attachments.value.length > 0)
})
const selectedKind = computed(() => kinds.value.includes(kind.value) ? kind.value : kinds.value[0])
let disposed = false

watch(() => props.runState, () => { kind.value = '' })

watch(() => props.question?.decisionId, id => {
  if (!id) return
  feedback.value = ''
  error.value = ''
  // 不能将上次结果未知的原消息当作新问题的答案重放。
  if (pending.value) {
    pending.value = null
    draft.value = ''
  }
})

function newMessage() {
  return withProvider({
    ...(attachments.value.length ? { attachments: attachments.value.map(file => file.path) } : {}),
    text: draft.value.trim(), kind: selectedKind.value, clientId: props.clientId, commandId: newCommandId(),
  })
}

async function sendMessage() {
  if (!canSend.value) return
  const card = props.question
  const retry = pending.value
  const command = card ? null : retry ?? newMessage()
  sending.value = true
  feedback.value = ''
  error.value = ''
  try {
    // accepted=false 表示原命令已入队，重试同一配对不会重复发送。
    const result = card
      ? await props.answer(card, { action: 'ANSWER', freeText: draft.value.trim() })
      : await props.send(command, { retry: !!retry })
    if (disposed) return
    const answered = card || result?.answered
    if (!answered) attachments.value = []
    feedback.value = answered ? '已提交回答。' : confirmations[command.kind]
    draft.value = ''
    pending.value = null
  } catch (failure) {
    if (disposed) return
    if (retry && props.question) {
      error.value = '已有新提问，请直接作答。原消息未重发。'
    } else if (card || props.question) {
      error.value = '回答未确认，请核对提问状态与答案长度。'
    } else if (!failure.status || failure.status >= 500) {
      pending.value = command
      error.value = '提交结果暂未确认。重试将沿用本次发送编号。'
    } else {
      pending.value = null
      error.value = '消息未能提交，请检查当前会话后重试。'
    }
  } finally {
    sending.value = false
  }
}

async function cancelTurn() {
  if (cancelling.value) return
  cancelling.value = true
  feedback.value = ''
  error.value = ''
  try {
    const result = await props.cancel()
    if (!disposed) feedback.value = result.requested ? '已请求取消当前回合。' : '当前回合已结束。'
  } catch {
    if (!disposed) error.value = '取消请求失败，请重试。'
  } finally {
    cancelling.value = false
  }
}

onBeforeUnmount(() => {
  disposed = true
  draft.value = ''
  pending.value = null
})
</script>

<template>
  <form class="composer" @submit.prevent="sendMessage">
    <div v-if="attachments.length" class="inline-controls">
      <span v-for="(file, i) in attachments" :key="file.path" class="attachment">
        {{ file.fileName }}
        <button type="button" :disabled="locked || !!pending" :aria-label="'移除 ' + file.fileName" @click="attachments.splice(i, 1)">×</button>
      </span>
      <small v-if="question">附件保留至下一条消息</small>
    </div>
    <label class="sr-only" for="chat-message">输入消息</label>
    <textarea
      id="chat-message"
      v-model="draft"
      rows="3"
      :placeholder="question ? '直接输入回答，或在上方卡片选择' : '输入要咨询的人事问题'"
      :disabled="locked || (!!pending && !question) || (!question && !kinds.length)"
    ></textarea>
    <div class="composer-actions">
      <FileUpload :rlzy-id="rlzyId" :disabled="locked || !!pending || !!question"
                  @busy="uploading = $event" @uploaded="attachments.push($event)" />
      <label v-if="kinds.length > 1 && !pending">
        <span class="sr-only">运行中发送方式</span>
        <select :value="selectedKind" @change="kind = $event.target.value">
          <option v-for="option in kinds" :key="option" :value="option">{{ labels[option] }}</option>
        </select>
      </label>
      <span v-if="question" class="section-note">发送即回答当前问题</span>
      <span v-else-if="runState === 'PARKED' && !busy" class="section-note">审批结束后继续处理排队消息</span>
      <button v-if="runState === 'RUNNING'" type="button" class="secondary-button" :disabled="cancelling" @click="cancelTurn">
        取消回合
      </button>
      <button class="primary-button" :disabled="!canSend">
        <template v-if="sending">正在提交…</template>
        <template v-else-if="question">发送回答</template>
        <template v-else>{{ pending ? '重试发送' : labels[selectedKind] }}</template>
      </button>
    </div>
    <p v-if="feedback" class="section-note" role="status">{{ feedback }}</p>
    <p v-if="error" class="form-error" role="alert">{{ error }}</p>
  </form>
</template>
