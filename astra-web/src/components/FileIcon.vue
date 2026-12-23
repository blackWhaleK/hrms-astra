<script setup>
import { computed } from 'vue'
import AstraIcon from './AstraIcon.vue'

const props = defineProps({ path: String, directory: Boolean })
const format = computed(() => props.directory ? 'folder' : props.path.split('.').at(-1).toLowerCase())
const icon = computed(() => {
  if (props.directory) return 'folder'
  return ['csv', 'xlsx'].includes(format.value) ? 'sheet' : 'file'
})
</script>

<template>
  <span class="file-icon" :data-format="format"><AstraIcon :name="icon" :size="23" /></span>
</template>
