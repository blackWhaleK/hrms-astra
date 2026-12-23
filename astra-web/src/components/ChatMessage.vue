<script setup>
import { computed, inject, ref } from 'vue'
import { workspaceKey } from '../composables/useWorkspaceFiles.js'
import { splitAttachments } from '../timelineRows.js'
import MarkdownText from './MarkdownText.vue'
import AstraIcon from './AstraIcon.vue'

const props = defineProps({ message: Object })
const workspace = inject(workspaceKey, null)
const user = computed(() => splitAttachments(props.message.text))
const copied = ref('')
const footnote = computed(() => {
  const { model, elapsedMs } = props.message
  const parts = model ? [model] : []
  if (Number.isFinite(elapsedMs) && elapsedMs >= 0) {
    parts.push(elapsedMs < 1000 ? '用时 ' + elapsedMs + ' 毫秒' : '用时 ' + (elapsedMs / 1000).toFixed(1) + ' 秒')
  }
  return parts.join(' · ')
})
async function copy() {
  try {
    await navigator.clipboard.writeText(props.message.text)
    copied.value = '已复制'
  } catch {
    copied.value = '浏览器未允许复制，请手动选择正文'
  }
}
</script>

<template>
  <article class="chat-message" :data-role="message.role">
    <template v-if="message.role === 'ASSISTANT'">
      <h3>助手</h3>
      <MarkdownText :text="message.text" />
      <footer v-if="!message.streaming" class="reply-actions">
        <button class="icon-button" aria-label="复制回复" title="复制回复" @click="copy"><AstraIcon name="copy" :size="16" /></button>
        <small role="status">{{ copied }}</small>
        <small v-if="footnote">{{ footnote }}</small>
      </footer>
    </template>
    <template v-else>
      <p v-if="user.text" class="plain-text">{{ user.text }}</p>
      <div v-if="user.attachments.length" class="chips">
        <button v-for="(file, index) in user.attachments" :key="index" class="attachment" :title="file.path"
                @click="workspace.preview(file.path)">
          <AstraIcon name="file" :size="15" />{{ file.fileName }}
        </button>
      </div>
    </template>
  </article>
</template>
