<script setup>
defineProps({
  rows: { type: Array, required: true },
  heading: { type: String, required: true },
  options: { type: Array, default: () => [] },
})
const emit = defineEmits(['add', 'remove'])
</script>

<template>
  <fieldset>
    <legend>{{ heading }}</legend>
    <div v-for="(row, index) in rows" :key="row.id" class="admin-key-value">
      <input v-model.trim="row.key" :aria-label="heading + '字段'" placeholder="字段路径或名称" required />
      <select v-if="options.length" v-model="row.value" :aria-label="heading + '类型'" required>
        <option v-for="[value, label] in options" :key="value" :value="value">{{ label }}</option>
      </select>
      <input v-else v-model="row.value" :aria-label="heading + '模板'" placeholder="值模板" required />
      <button class="secondary-button" type="button" :aria-label="'移除第 ' + (index + 1) + ' 项'"
              @click="emit('remove', index)">移除</button>
    </div>
    <button class="secondary-button" type="button" @click="emit('add')">添加字段</button>
  </fieldset>
</template>
