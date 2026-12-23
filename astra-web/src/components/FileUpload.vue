<script setup>
import { onBeforeUnmount, ref } from 'vue'
import { uploadFile } from '../composables/useWorkspaceFiles.js'

const props = defineProps({
  rlzyId: { type: String, required: true },
  disabled: Boolean,
  headless: Boolean,
  remaining: Number,
  label: { type: String, default: '添加附件' },
})
const emit = defineEmits(['uploaded', 'busy'])
const input = ref()
const status = ref('')
const error = ref('')
const lifetime = new AbortController()
onBeforeUnmount(() => lifetime.abort())

defineExpose({ open: () => input.value.click() })

async function select() {
  if (props.disabled || status.value) return
  const files = Array.from(input.value.files)
  input.value.value = ''
  error.value = ''
  if (files.length > props.remaining) {
    error.value = '还可添加 ' + props.remaining + ' 个附件，请重新选择。'
    return
  }
  emit('busy', true)
  for (const [index, file] of files.entries()) {
    const progress = percent => { status.value = '上传 ' + (index + 1) + '/' + files.length + ' · ' + percent + '%' }
    progress(0)
    try {
      const receipt = await uploadFile(props.rlzyId, file, progress, lifetime.signal)
      if (!lifetime.signal.aborted) emit('uploaded', receipt)
    } catch (failure) {
      if (lifetime.signal.aborted) return
      const reason = failure.status === 413 ? '文件过大或配额不足' : '上传失败，请检查格式或网络'
      error.value += file.name + ' · ' + reason + '。'
    }
  }
  status.value = ''
  emit('busy', false)
}
</script>

<template>
  <div class="file-upload inline-controls">
    <input ref="input" type="file" multiple hidden accept=".txt,.md,.csv,.json,.xlsx,.docx,.pdf" @change="select">
    <button v-if="!headless" type="button" class="secondary-button" :disabled="disabled || !!status" @click="input.click()">
      <span aria-hidden="true">＋</span> {{ label }}
    </button>
    <small v-if="status" role="status">{{ status }}</small>
    <small v-if="error" role="alert" class="form-error">{{ error }}</small>
  </div>
</template>
