<script setup>
import { onScopeDispose, ref, watch } from 'vue'
import { adminError, adminPath } from '../../admin.js'
import { stableJson } from '../../traceDiff.js'

const props = defineProps({
  api: { type: Function, required: true },
  id: { type: String, required: true },
  draft: { type: Object, required: true },
})
const preview = ref(null)
const status = ref('')
let timer
let pending

function cancel() {
  clearTimeout(timer)
  pending?.abort()
}

watch(() => [props.id, props.draft], ([id, draft]) => {
  cancel()
  preview.value = null
  status.value = ''
  if (!id || !draft.persona.trim() || !draft.primaryModel || !draft.maxSteps) return
  status.value = '正在渲染预览…'
  timer = setTimeout(async () => {
    const request = new AbortController()
    pending = request
    try {
      const result = await props.api(adminPath('agents', id, 'preview-prompt'), {
        method: 'POST', body: draft, signal: request.signal,
      })
      if (request.signal.aborted) return
      preview.value = result
      status.value = ''
    } catch (failure) {
      if (!request.signal.aborted) status.value = adminError(failure)
    }
  }, 300)
}, { deep: true, immediate: true })
onScopeDispose(cancel)
</script>

<template>
  <aside class="admin-previews" aria-label="分段提示词与工具预览">
    <h3>System Prompt 预览</h3>
    <p v-if="status" class="section-note" role="status">{{ status }}</p>
    <p v-else-if="!preview" class="section-note">{{ id ? '填写角色提示词和主模型后自动预览。' : '创建草稿后可预览。' }}</p>
    <template v-else>
      <p class="section-note">运行时上下文使用当前管理员身份预览。</p>
      <details v-for="(section, index) in preview.promptSections" :key="`${section.source}:${section.name}:${index}`" class="admin-detail" open>
        <summary>{{ section.name }} <small>{{ section.source }} · {{ section.revision }}</small></summary>
        <pre>{{ section.text }}</pre>
      </details>
      <h3>绑定工具 <small>{{ preview.toolSnapshots.length }} 项</small></h3>
      <p v-if="!preview.toolSnapshots.length" class="section-note">未绑定工具。</p>
      <details v-for="tool in preview.toolSnapshots" :key="tool.name" class="admin-detail">
        <summary>{{ tool.name }} <small>{{ tool.source }} · {{ tool.rev }}</small></summary>
        <p>{{ tool.description }}</p><pre>{{ stableJson(tool.schema) }}</pre>
      </details>
    </template>
  </aside>
</template>
