<script setup>
import { computed, nextTick, onMounted, ref } from 'vue'
import { adminPath } from '../../admin.js'
import { useAdminAction } from '../../composables/useAdminAction.js'
import ApprovalGroupEditor from './ApprovalGroupEditor.vue'
import ApprovalRuleEditor from './ApprovalRuleEditor.vue'

const props = defineProps({ api: { type: Function, required: true } })
const groups = ref([])
const rules = ref([])
const tab = ref('groups')
const selection = ref(null)
const editor = ref(null)
const revision = ref(0)
const inGroups = computed(() => tab.value === 'groups')
const rows = computed(() => inGroups.value ? groups.value : rules.value)
const rowId = row => inGroups.value ? row.groupId : row.ruleId
const { busy, error, notice, run } = useAdminAction()

async function select(row) {
  selection.value = row
  revision.value++
  if (inGroups.value && row) {
    await nextTick()
    await editor.value?.loadMembers()
  }
}

function refresh() {
  run(async () => {
    const id = selection.value && rowId(selection.value)
    const data = await Promise.all([props.api(adminPath('approval-groups')), props.api(adminPath('approval-rules'))])
    groups.value = data[0]
    rules.value = data[1]
    await select(rows.value.find(row => rowId(row) === id) ?? rows.value[0] ?? null)
  })
}

function changeTab(value) {
  tab.value = value
  run(() => select(rows.value[0] ?? null))
}

function saved(row) {
  const collection = inGroups.value ? groups : rules
  collection.value = [...collection.value.filter(item => rowId(item) !== rowId(row)), row]
  return select(row)
}

function deleted(id) {
  const collection = inGroups.value ? groups : rules
  collection.value = collection.value.filter(row => rowId(row) !== id)
  return select(collection.value[0] ?? null)
}

onMounted(refresh)
</script>

<template>
  <div class="admin-layout">
    <aside class="admin-index surface">
      <div class="admin-heading"><h2>审批配置</h2><button type="button" class="secondary-button" :disabled="busy" @click="select(null)">新建</button></div>
      <div class="admin-inline admin-index-filter">
        <button type="button" class="secondary-button" :aria-pressed="inGroups" :disabled="busy" @click="changeTab('groups')">审批组</button>
        <button type="button" class="secondary-button" :aria-pressed="!inGroups" :disabled="busy" @click="changeTab('rules')">路由规则</button>
      </div>
      <button v-for="row in rows" :key="rowId(row)" class="admin-item" type="button" :disabled="busy"
              :aria-current="selection && rowId(selection) === rowId(row) ? 'true' : undefined" @click="run(() => select(row))">
        <strong>{{ inGroups ? row.name : row.ruleId }}</strong>
        <small>{{ inGroups ? row.groupId : row.groupId + ' · 优先级 ' + row.priority }}{{ row.enabled ? '' : ' · 停用' }}</small>
      </button>
      <button class="secondary-button admin-refresh" type="button" :disabled="busy" @click="refresh">刷新</button>
    </aside>
    <section class="admin-card surface">
      <p v-if="error" class="form-error" role="alert">{{ error }}</p>
      <p v-if="notice" class="admin-notice" role="status">{{ notice }}</p>
      <ApprovalGroupEditor v-if="inGroups" ref="editor" :key="revision" :group="selection" :api="api" :busy="busy" :run="run"
                           @saved="saved" @deleted="deleted" />
      <ApprovalRuleEditor v-else :key="revision" :rule="selection" :groups="groups" :api="api" :busy="busy" :run="run"
                          @saved="saved" @deleted="deleted" />
    </section>
  </div>
</template>
