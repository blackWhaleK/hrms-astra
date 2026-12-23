<script setup>
import { inject } from 'vue'
import { fileSize, workspaceKey } from '../composables/useWorkspaceFiles.js'
defineProps({ file: { type: Object, required: true } })
const { preview, download } = inject(workspaceKey)
</script>

<template>
  <article class="timeline-card artifact">
    <h3>{{ file.title || file.fileName }}</h3>
    <p v-if="file.description">{{ file.description }}</p>
    <p class="section-note">{{ file.fileName }} · {{ fileSize(file.sizeBytes) }}</p>
    <div class="inline-controls">
      <button type="button" class="secondary-button" @click="preview(file.path)">在线预览</button>
      <button type="button" class="primary-button" @click="download(file.path)">下载</button>
    </div>
  </article>
</template>
