<script setup>
import { inject, ref, watch } from 'vue'
import { fileName, fileSize, workspaceKey } from '../composables/useWorkspaceFiles.js'
import FileIcon from './FileIcon.vue'
import AstraIcon from './AstraIcon.vue'
import FilePreview from './FilePreview.vue'
import FileUpload from './FileUpload.vue'

defineProps({ rlzyId: { type: String, required: true } })
const { state, browse, choose, download, preview, remove, close } = inject(workspaceKey)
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
  <dialog ref="dialog" class="policy-drawer workspace-drawer" :class="{ previewing: state.path }" aria-labelledby="workspace-title" @cancel.prevent="close">
    <template v-if="state.open">
      <header class="timeline-card-heading">
        <h2 id="workspace-title">
          <template v-if="state.path">在线预览</template>
          <template v-else>{{ state.picking ? '从我的文件选择' : '我的文件' }}</template>
        </h2>
        <button class="icon-button" aria-label="关闭" @click="close"><AstraIcon name="close" /></button>
      </header>
      <p v-if="state.error" role="alert" class="form-error">{{ state.error }}</p>
      <span v-if="state.busy" role="status" class="section-note">正在加载…</span>
      <template v-if="state.path">
        <div class="file-tile">
          <FileIcon :path="state.path" />
          <strong>{{ fileName(state.path) }}</strong>
          <div class="inline-controls">
            <button class="secondary-button" @click="browse(state.directory)">返回我的文件</button>
            <button class="primary-button" @click="download(state.path)">下载</button>
          </div>
        </div>
        <FilePreview />
      </template>
      <template v-else>
        <div v-if="state.listing" class="quota">
          <small>已用 {{ fileSize(state.listing.usedBytes) }} / {{ fileSize(state.listing.quotaBytes) }}</small>
          <progress aria-label="个人存储用量" :value="state.listing.usedBytes" :max="state.listing.quotaBytes"></progress>
        </div>
        <FileUpload v-if="!state.picking" label="上传至 uploads" :rlzy-id="rlzyId" :disabled="state.busy"
                    @busy="uploading = $event" @uploaded="browse('uploads')" />
        <div class="inline-controls">
          <button class="secondary-button" :disabled="!state.directory || uploading"
                  @click="browse(state.directory.split('/').slice(0, -1).join('/'))">上一级</button>
          <strong>/{{ state.directory }}</strong>
          <button class="secondary-button" :disabled="state.busy || uploading" @click="browse(state.directory)">刷新</button>
        </div>
        <ul v-if="state.listing" class="workspace-list">
          <li v-for="item in state.listing.items" :key="item.path" class="file-tile">
            <FileIcon :path="item.path" :directory="item.kind === 'dir'" />
            <div>
              <button class="file-name" :disabled="uploading" @click="item.kind === 'dir' ? browse(item.path) : preview(item.path)">
                {{ fileName(item.path) }}{{ item.kind === 'dir' ? '/' : '' }}
              </button>
              <small v-if="item.kind === 'file'">{{ fileName(item.path).split('.').at(-1).toUpperCase() }} · {{ fileSize(item.sizeBytes) }}</small>
            </div>
            <div class="inline-controls">
              <button v-if="!state.picking" class="trash" :disabled="state.busy || uploading" @click="trash(item.path)">删除</button>
              <template v-if="item.kind === 'file'">
                <button class="secondary-button" :disabled="uploading" @click="preview(item.path)">
                  <AstraIcon name="eye" :size="16" />在线预览
                </button>
                <button v-if="state.picking" class="primary-button" :disabled="state.selected.includes(item.path)" @click="choose(item)">
                  {{ state.selected.includes(item.path) ? '已添加' : '添加附件' }}
                </button>
                <button v-else class="file-download" @click="download(item.path)"><AstraIcon name="download" :size="16" />下载</button>
              </template>
            </div>
          </li>
          <li v-if="!state.listing.items.length" class="section-note">目录为空</li>
        </ul>
      </template>
    </template>
  </dialog>
</template>
