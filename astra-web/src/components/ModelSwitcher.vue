<script setup>
import { computed, inject } from 'vue'
import { modelProviderKey } from '../composables/useModelProvider.js'
import AstraIcon from './AstraIcon.vue'

const { providers, visible, selected, select } = inject(modelProviderKey)
const current = computed(() => providers.value.find(item => item.providerId === selected.value))
</script>

<template>
  <label v-if="visible" class="select-pill model-switcher" :title="current?.model + ' · 下一回合生效'">
    <span class="truncate">{{ current?.label }}</span><AstraIcon name="down" :size="14" />
    <select aria-label="切换模型" :value="selected" @change="select($event.target.value)">
      <option v-for="item in providers" :key="item.providerId" :value="item.providerId">{{ item.label }}</option>
    </select>
  </label>
</template>
