<script setup>
import { inject, ref, watch } from 'vue'
import { fileName, fileSize, workspaceKey } from '../composables/useWorkspaceFiles.js'
import FilePreview from './FilePreview.vue'
import FileUpload from './FileUpload.vue'

defineProps({ rlzyId: { type: String, required: true } })
const { state, browse, download, preview, remove, close } = inject(workspaceKey)
const dialog = ref()
const uploading = ref(false)
watch(() => state.open, open => {
  if (open) dialog.value.showModal()
  else {
    uploading.value = false
    dialog.value.close()
  }
}, { flush: 'post' })

function trash(path) {
  if (window.confirm('将“' + path + '”移入回收站？目录下的文件会一并移入。')) remove(path)
}
</script>

<template>
  <dialog ref="dialog" class="policy-drawer workspace-drawer" aria-labelledby="workspace-title" @cancel.prevent="close">
    <template v-if="state.open">
      <header class="timeline-card-heading">
        <h2 id="workspace-title">{{ state.path ? '在线预览' : '我的文件' }}</h2>
        <button class="secondary-button" @click="close">关闭</button>
      </header>
      <p v-if="state.error" role="alert" class="form-error">{{ state.error }}</p>
      <span v-if="state.busy" role="status" class="section-note">正在加载…</span>
      <template v-if="state.path">
        <div class="inline-controls">
          <button class="secondary-button" @click="browse(state.directory)">返回我的文件</button>
          <strong>{{ fileName(state.path) }}</strong>
          <button class="primary-button" @click="download(state.path)">下载</button>
        </div>
        <FilePreview />
      </template>
      <template v-else>
        <div v-if="state.listing" class="quota">
          <small>已用 {{ fileSize(state.listing.usedBytes) }} / {{ fileSize(state.listing.quotaBytes) }}</small>
          <progress aria-label="个人存储用量" :value="state.listing.usedBytes" :max="state.listing.quotaBytes"></progress>
        </div>
        <FileUpload label="上传至 uploads" :rlzy-id="rlzyId" :disabled="state.busy"
                    @busy="uploading = $event" @uploaded="browse('uploads')" />
        <div class="inline-controls">
          <button class="secondary-button" :disabled="!state.directory || uploading"
                  @click="browse(state.directory.split('/').slice(0, -1).join('/'))">上一级</button>
          <strong>/{{ state.directory }}</strong>
          <button class="secondary-button" :disabled="state.busy || uploading" @click="browse(state.directory)">刷新</button>
        </div>
        <ul v-if="state.listing" class="workspace-list">
          <li v-for="item in state.listing.items" :key="item.path">
            <button class="file-name" :disabled="uploading" @click="item.kind === 'dir' ? browse(item.path) : preview(item.path)">
              {{ fileName(item.path) }}{{ item.kind === 'dir' ? '/' : '' }}
            </button>
            <div class="inline-controls">
              <template v-if="item.kind === 'file'">
                <small>{{ fileSize(item.sizeBytes) }}</small>
                <button class="secondary-button" :disabled="uploading" @click="preview(item.path)">预览</button>
                <button class="secondary-button" @click="download(item.path)">下载</button>
              </template>
              <button class="secondary-button" :disabled="state.busy || uploading" @click="trash(item.path)">删除</button>
            </div>
          </li>
          <li v-if="!state.listing.items.length" class="section-note">目录为空</li>
        </ul>
      </template>
    </template>
  </dialog>
</template>
