<script setup>
import { inject } from 'vue'
import { modelProviderKey } from '../composables/useModelProvider.js'

const { providers, visible, selected, select } = inject(modelProviderKey)
</script>

<template>
  <div v-if="visible" class="model-switcher" role="group" aria-label="下一回合模型">
    <button
      v-for="provider in providers" :key="provider.providerId" type="button"
      :aria-pressed="selected === provider.providerId" :title="provider.model"
      @click="select(provider.providerId)"
    >{{ provider.label }}</button>
  </div>
</template>

<style scoped>
.model-switcher {
  display: flex;
  flex-wrap: wrap;
  gap: 3px;
  padding: 3px;
  background: #f1f3f9;
  border: 1px solid var(--border);
  border-radius: 9px;
}
button {
  border: 0;
  border-radius: 6px;
  padding: 5px 10px;
  background: transparent;
  font-size: .84rem;
  color: var(--muted);
  overflow-wrap: anywhere;
}
button:hover { color: var(--accent); }
button[aria-pressed="true"] {
  color: #314791;
  font-weight: 650;
  background: #fff;
  box-shadow: 0 1px 3px #20294222;
}
</style>
