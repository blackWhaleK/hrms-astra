<script setup>
import FileIcon from './FileIcon.vue'
import AstraIcon from './AstraIcon.vue'
import { inject } from 'vue'
import { fileSize, workspaceKey } from '../composables/useWorkspaceFiles.js'
defineProps({ file: { type: Object, required: true } })
const { preview, download } = inject(workspaceKey)
</script>

<template>
  <article class="timeline-card artifact">
    <FileIcon :path="file.path" />
    <div class="grow">
      <h3>{{ file.title || file.fileName }}</h3>
      <p v-if="file.description">{{ file.description }}</p>
      <p v-if="file.title && file.title !== file.fileName" class="section-note">{{ file.fileName }} · {{ fileSize(file.sizeBytes) }}</p>
      <p v-else class="section-note">{{ fileSize(file.sizeBytes) }}</p>
    </div>
    <div class="inline-controls">
      <button type="button" class="secondary-button" aria-label="在线预览" @click="preview(file.path)">
        <AstraIcon name="eye" :size="16" /><span>在线预览</span>
      </button>
      <button type="button" class="file-download" aria-label="下载" @click="download(file.path)">
        <AstraIcon name="download" :size="16" /><span>下载</span>
      </button>
    </div>
  </article>
</template>
