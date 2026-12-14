<script setup>
import { computed, inject, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { modelProviderKey } from '../composables/useModelProvider.js'
import { newCommandId } from '../commandId.js'
import { messageKinds } from '../conversation.js'

const props = defineProps({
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
const draft = ref('')
const kind = ref('')
const sending = ref(false)
const cancelling = ref(false)
const pending = shallowRef(null)
const feedback = ref('')
const error = ref('')
const kinds = computed(() => messageKinds(props.runState))
const selectedKind = computed(() => kinds.value.includes(kind.value) ? kind.value : kinds.value[0])
let disposed = false

watch(() => props.runState, () => { kind.value = '' })

async function sendMessage() {
  if (sending.value || (!pending.value && (!selectedKind.value || !draft.value.trim()))) return
  const command = pending.value ?? withProvider({
    text: draft.value.trim(), kind: selectedKind.value, clientId: props.clientId, commandId: newCommandId(),
  })
  sending.value = true
  feedback.value = ''
  error.value = ''
  try {
    // accepted=false 表示原命令已入队，重试同一配对不会重复发送。
    await props.send(command)
    if (disposed) return
    feedback.value = confirmations[command.kind]
    draft.value = ''
    pending.value = null
  } catch (failure) {
    if (disposed) return
    if (!failure.status || failure.status >= 500) {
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
    <label class="sr-only" for="chat-message">输入消息</label>
    <textarea
      id="chat-message"
      v-model="draft"
      rows="3"
      placeholder="输入要咨询的人事问题"
      :disabled="sending || Boolean(pending) || !kinds.length"
    ></textarea>
    <div class="composer-actions">
      <label v-if="kinds.length > 1 && !pending">
        <span class="sr-only">运行中发送方式</span>
        <select :value="selectedKind" @change="kind = $event.target.value">
          <option v-for="option in kinds" :key="option" :value="option">{{ labels[option] }}</option>
        </select>
      </label>
      <span v-if="runState === 'PARKED'" class="section-note">审批结束后继续处理排队消息</span>
      <button v-if="runState === 'RUNNING'" type="button" class="secondary-button" :disabled="cancelling" @click="cancelTurn">
        取消回合
      </button>
      <button class="primary-button" :disabled="sending || (!pending && (!draft.trim() || !selectedKind))">
        {{ sending ? '正在提交…' : pending ? '重试发送' : labels[selectedKind] }}
      </button>
    </div>
    <p v-if="feedback" class="section-note" role="status">{{ feedback }}</p>
    <p v-if="error" class="form-error" role="alert">{{ error }}</p>
  </form>
</template>
