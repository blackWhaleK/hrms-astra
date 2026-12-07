<script setup>
import { ref, watch } from 'vue'
import TraceDiffGroup from '../TraceDiffGroup.vue'
import { catalogPath, catalogDiff, formatTime, queryPath } from '../../admin.js'
import { useAdminAction } from '../../composables/useAdminAction.js'

const props = defineProps({
  api: { type: Function, required: true },
  type: { type: String, required: true },
  entry: { type: Object, required: true },
  revisions: { type: Array, required: true },
  disabled: Boolean,
})
const emit = defineEmits(['rollback', 'edit-version'])
const from = ref(null)
const to = ref(null)
const diffGroups = ref([])
const { busy, error, run } = useAdminAction()

watch(() => props.revisions, rows => {
  to.value = props.entry.activeRevision || rows[0]?.revision
  from.value = rows.find(row => row.revision !== to.value)?.revision ?? to.value
  diffGroups.value = []
}, { immediate: true })

function compare() {
  run(async () => {
    const path = queryPath(catalogPath(props.type, props.entry.id, 'diff'), { from: from.value, to: to.value })
    const response = await props.api(path)
    diffGroups.value = catalogDiff(props.type, response.from, response.to)
  })
}
</script>

<template>
  <details class="admin-history" :key="entry.id">
    <summary>版本历史 <small>{{ revisions.length }} 个修订</small></summary>
    <p v-if="!revisions.length" class="section-note">草稿尚未发布。</p>
    <template v-else>
      <ul class="admin-revisions">
        <li v-for="row in revisions" :key="row.revision">
          <div><strong>v{{ row.revision }}</strong> <span v-if="row.revision === entry.activeRevision" class="admin-state">生效</span>
            <p>{{ row.changelog || '—' }}</p>
            <small>{{ row.publishedBy }} · {{ formatTime(row.publishedAt) }}</small>
          </div>
          <div class="admin-inline">
            <button class="secondary-button" type="button" :disabled="disabled" @click="emit('edit-version', row.revision)">载入编辑</button>
            <button v-if="row.revision !== entry.activeRevision" class="secondary-button" type="button" :disabled="disabled"
                    @click="emit('rollback', row.revision)">回滚至 v{{ row.revision }}</button>
          </div>
        </li>
      </ul>
      <form v-if="revisions.length >= 2" class="admin-inline admin-compare" @submit.prevent="compare">
        <label>基准版本<select v-model.number="from" :disabled="busy">
          <option v-for="row in revisions" :key="row.revision" :value="row.revision">v{{ row.revision }}</option>
        </select></label>
        <label>对比版本<select v-model.number="to" :disabled="busy">
          <option v-for="row in revisions" :key="row.revision" :value="row.revision">v{{ row.revision }}</option>
        </select></label>
        <button type="submit" class="secondary-button" :disabled="busy || from === to">比较</button>
      </form>
      <p v-if="error" class="form-error" role="alert">{{ error }}</p>
      <TraceDiffGroup v-for="group in diffGroups" :key="group.id" :group="group" />
    </template>
  </details>
</template>
