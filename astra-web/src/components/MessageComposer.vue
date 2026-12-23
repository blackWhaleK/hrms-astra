<script setup>
import { computed, inject, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { modelProviderKey } from '../composables/useModelProvider.js'
import { newCommandId } from '../commandId.js'
import { MAX_ATTACHMENTS, workspaceKey } from '../composables/useWorkspaceFiles.js'
import { sceneIcon } from '../scenes.js'
import AstraIcon from './AstraIcon.vue'
import ModelSwitcher from './ModelSwitcher.vue'
import FileUpload from './FileUpload.vue'
import { messageKinds } from '../conversation.js'

const props = defineProps({
  agents: { type: Array, default: () => [] },
  sceneId: String,
  sceneName: String,
  lockedScene: Boolean,
  question: Object,
  busy: Boolean,
  answer: Function,
  rlzyId: { type: String, required: true },
  runState: { type: String, required: true },
  clientId: { type: String, required: true },
  send: { type: Function, required: true },
  cancel: Function,
})
const emit = defineEmits(['scene'])
const workspace = inject(workspaceKey)
const menu = ref(false)
const editor = ref()
const upload = ref()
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
const attachDisabled = computed(() => locked.value || !!pending.value || !!props.question || uploading.value)
const remaining = computed(() => MAX_ATTACHMENTS - attachments.value.length)
const sendLabel = computed(() => {
  if (sending.value) return '正在提交…'
  if (props.question) return '发送回答'
  return pending.value ? '重试发送' : labels[selectedKind.value]
})
let disposed = false

function changeScene(event) {
  const agent = props.agents.find(item => item.agentId === event.target.value)
  // 原会话拒绝切换或用户取消时，原生选择框仍须展示锁定场景。
  event.target.value = props.sceneId
  if (agent) emit('scene', agent)
}

function attach(file) {
  if (disposed || !remaining.value || attachments.value.some(item => item.path === file.path)) return
  attachments.value.push(file)
}

function toggleMenu(event) {
  // Safari 鼠标点击按钮时不一定聚焦，主动聚焦后点击外部也能触发关闭。
  event.currentTarget.focus()
  menu.value = !menu.value
}

function chooseSource(local) {
  menu.value = false
  if (local) upload.value.open()
  else workspace.pick(attachments.value, attach)
}

function keydown(event) {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing || event.keyCode === 229) return
  event.preventDefault()
  return sendMessage()
}

function suggest(text) {
  if (locked.value || pending.value) return
  draft.value = text
  editor.value.focus()
}
defineExpose({ suggest })

watch(attachDisabled, disabled => { if (disabled) menu.value = false })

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
  if (workspace.state.picking) workspace.close()
  draft.value = ''
  pending.value = null
})
</script>

<template>
  <form class="composer" @submit.prevent="sendMessage">
    <div v-if="attachments.length" class="chips">
      <span v-for="(file, i) in attachments" :key="file.path" class="attachment" :title="file.path">
        <AstraIcon name="file" :size="15" /><span class="truncate">{{ file.fileName }}</span>
        <button type="button" :disabled="locked || !!pending" :aria-label="'移除 ' + file.fileName" @click="attachments.splice(i, 1)">×</button>
      </span>
      <small v-if="question">附件保留至下一条消息</small>
    </div>
    <textarea ref="editor" v-model="draft" rows="2" aria-label="输入消息" @keydown="keydown"
              :placeholder="question ? '直接输入回答，或在上方卡片选择' : '描述你想完成的事，或点击 ＋ 添加附件'"
              :disabled="locked || (!!pending && !question) || (!question && !kinds.length)"></textarea>
    <FileUpload ref="upload" headless :remaining="remaining" :rlzy-id="rlzyId" :disabled="attachDisabled"
                @busy="uploading = $event" @uploaded="attach" />
    <div v-if="runState !== 'IDLE'" class="inline-controls">
      <select v-if="kinds.length > 1 && !pending" aria-label="运行中发送方式" :value="selectedKind" @change="kind = $event.target.value">
        <option v-for="option in kinds" :key="option" :value="option">{{ labels[option] }}</option>
      </select>
      <span v-if="question" class="section-note">发送即回答当前问题</span>
      <span v-else-if="runState === 'PARKED' && !busy" class="section-note">审批结束后继续处理排队消息</span>
      <button v-if="runState === 'RUNNING'" type="button" class="secondary-button" :disabled="cancelling" @click="cancelTurn">
        取消回合
      </button>
    </div>
    <div class="composer-actions">
      <div class="attach-source" @keydown.esc="menu = false" @focusout="!$event.currentTarget.contains($event.relatedTarget) && (menu = false)">
        <button class="icon-button add" type="button" aria-label="添加附件" :aria-expanded="menu"
                :disabled="attachDisabled || !remaining" @click="toggleMenu"><AstraIcon name="plus" /></button>
        <div v-if="menu" class="attachment-menu" @mousedown.prevent>
          <button type="button" @click="chooseSource(true)">
            <AstraIcon name="upload" /><span>从本机上传<small>支持多选，单个文件限 20 MB</small></span>
          </button>
          <button type="button" @click="chooseSource(false)">
            <AstraIcon name="folder" /><span>从我的文件选择<small>引用工作区已有文件</small></span>
          </button>
        </div>
      </div>
      <label class="select-pill scene-switcher" :title="lockedScene ? '当前场景已锁定，切换需开启新对话' : '选择场景'">
        <AstraIcon :name="lockedScene ? 'lock' : sceneIcon(sceneId)" :size="15" />
        <span class="truncate">{{ sceneName || sceneId }}</span><AstraIcon name="down" :size="14" />
        <select :aria-label="lockedScene ? '场景已锁定，选择其他场景将开启新对话' : '选择场景'"
                :disabled="locked || !!pending" :value="sceneId" @change="changeScene">
          <option v-if="lockedScene && !sceneName" :value="sceneId">{{ sceneId }}</option>
          <option v-for="agent in agents" :key="agent.agentId" :value="agent.agentId">{{ agent.name }}</option>
        </select>
      </label>
      <span class="grow"></span>
      <ModelSwitcher />
      <button type="submit" class="send" :aria-label="sendLabel" :title="sendLabel" :disabled="!canSend">
        <AstraIcon name="up" /><span class="sr-only">{{ sendLabel }}</span>
      </button>
    </div>
    <small v-if="!remaining" class="section-note">已达 {{ MAX_ATTACHMENTS }} 个附件上限</small>
    <p v-if="feedback" class="section-note" role="status">{{ feedback }}</p>
    <p v-if="error" class="form-error" role="alert">{{ error }}</p>
  </form>
</template>
