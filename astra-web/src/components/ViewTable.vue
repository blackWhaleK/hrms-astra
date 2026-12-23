<script setup>
import { computed, ref, watch } from 'vue'

const props = defineProps({ spec: { type: Object, required: true } })
const PAGE_SIZE = 10
const term = ref('')
const sortBy = ref(-1)
const descending = ref(false)
const page = ref(0)
const columns = computed(() => props.spec.columns.map(col => typeof col === 'string' ? { key: col } : col))
const rows = computed(() => {
  const query = term.value.trim().toLowerCase()
  const visible = props.spec.rows.map(row => Array.isArray(row) ? row : columns.value.map(col => row[col.key]))
    .filter(row => row.some(cell => String(cell ?? '').toLowerCase().includes(query)))
  const key = sortBy.value
  if (key < 0) return visible
  const compare = new Intl.Collator('zh-CN', { numeric: true })
  return visible.sort((a, b) => {
    const order = typeof a[key] === 'number' && typeof b[key] === 'number'
      ? a[key] - b[key] : compare.compare(a[key] ?? '', b[key] ?? '')
    return descending.value ? -order : order
  })
})
const current = computed(() => rows.value.slice(page.value * PAGE_SIZE, (page.value + 1) * PAGE_SIZE))
watch(term, () => { page.value = 0 })

const direction = computed(() => descending.value ? 'descending' : 'ascending')
const arrow = computed(() => descending.value ? '↓' : '↑')

function sort(index) {
  descending.value = sortBy.value === index && !descending.value
  sortBy.value = index
  page.value = 0
}
</script>

<template>
  <div class="view-table">
    <input v-model="term" type="search" placeholder="筛选表格…" aria-label="快速过滤表格">
    <div class="table-scroll">
      <table>
        <thead><tr>
          <th v-for="(column, index) in columns" :key="column.key" scope="col"
              :aria-sort="sortBy === index ? direction : 'none'">
            <button type="button" @click="sort(index)">{{ column.label ?? column.title ?? column.key }}
              <span aria-hidden="true">{{ sortBy === index ? arrow : '↕' }}</span>
            </button>
          </th>
        </tr></thead>
        <tbody><tr v-for="(row, index) in current" :key="index">
          <td v-for="(cell, col) in row" :key="col">{{ cell }}</td>
        </tr></tbody>
      </table>
    </div>
    <div class="inline-controls section-note">
      <span>共 {{ rows.length }} 条</span>
      <template v-if="rows.length > PAGE_SIZE">
        <button type="button" class="secondary-button" :disabled="!page" @click="page--">上一页</button>
        <span>{{ page + 1 }} / {{ Math.ceil(rows.length / PAGE_SIZE) }}</span>
        <button type="button" class="secondary-button" :disabled="(page + 1) * PAGE_SIZE >= rows.length" @click="page++">下一页</button>
      </template>
    </div>
  </div>
</template>
