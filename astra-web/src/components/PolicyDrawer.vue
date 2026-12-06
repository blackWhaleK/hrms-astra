<script setup>
import { ref } from 'vue'

const props = defineProps({ citations: { type: Array, required: true } })
const emit = defineEmits(['close'])
const dialog = ref(null)

function openDrawer() {
  dialog.value.showModal()
}

defineExpose({ openDrawer })
</script>

<template>
  <dialog ref="dialog" class="policy-drawer" aria-labelledby="policy-drawer-title" @close="emit('close')">
    <header class="timeline-card-heading">
      <h2 id="policy-drawer-title">制度出处</h2>
      <form method="dialog">
        <button class="secondary-button">关闭</button>
      </form>
    </header>
    <ul class="policy-citations">
      <li v-for="(citation, index) in props.citations" :key="index">
        <h3>{{ citation.title }}</h3>
        <p class="section-note">{{ citation.sectionPath }} · 版本 {{ citation.version }}</p>
        <p class="plain-text">{{ citation.content }}</p>
      </li>
    </ul>
  </dialog>
</template>
