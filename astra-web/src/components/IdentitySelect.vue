<script setup>
defineProps({
  label: { type: String, required: true },
  identities: { type: Array, required: true },
  selected: { type: String, default: '' },
})

const emit = defineEmits(['select'])
</script>

<template>
  <label class="identity-select">
    <span>{{ label }}</span>
    <select :value="selected" @change="emit('select', $event.target.value)">
      <option value="" disabled>选择模拟员工</option>
      <option v-for="identity in identities" :key="identity.rlzy_id" :value="identity.rlzy_id">
        {{ identity.name }} · {{ identity.rlzy_id }}
      </option>
    </select>
  </label>
</template>
