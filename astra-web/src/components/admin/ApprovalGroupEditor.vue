<script setup>
import { ref } from 'vue'
import { adminPath, queryPath } from '../../admin.js'

const props = defineProps({
  api: { type: Function, required: true },
  group: { type: Object, default: null },
  busy: Boolean,
  run: { type: Function, required: true },
})
const emit = defineEmits(['saved', 'deleted'])
const draft = ref(props.group ? { ...props.group } : { groupId: '', name: '', description: '', enabled: true })
const members = ref([])
const query = ref('')
const candidates = ref([])
const searched = ref(false)
const path = (operation) => adminPath('approval-groups', props.group?.groupId, operation)

async function loadMembers() {
  members.value = await props.api(path('members'))
}

function save() {
  props.run(async () => {
    const saved = await props.api(path(), { method: props.group ? 'PUT' : 'POST', body: draft.value })
    emit('saved', saved)
  }, '审批组已保存。')
}

function removeGroup() {
  if (!window.confirm('删除审批组「' + props.group.name + '」？')) return
  props.run(async () => {
    await props.api(path(), { method: 'DELETE' })
    emit('deleted', props.group.groupId)
  }, '审批组已删除。')
}

function findCandidates() {
  props.run(async () => {
    const endpoint = queryPath(adminPath('approval-groups', 'member-candidates'), { query: query.value })
    candidates.value = await props.api(endpoint)
    searched.value = true
  })
}

function addMember(candidate) {
  props.run(async () => {
    await props.api(path('members'), { method: 'POST', body: { rlzy_id: candidate.rlzy_id } })
    await loadMembers()
  }, '成员已加入。')
}

function removeMember(member) {
  props.run(async () => {
    await props.api(path('members') + '/' + encodeURIComponent(member.rlzy_id), { method: 'DELETE' })
    await loadMembers()
  }, '成员已移除。')
}

defineExpose({ loadMembers })
</script>

<template>
  <header class="admin-heading">
    <h2>{{ group ? group.name : '新建审批组' }}</h2>
    <button v-if="group" class="secondary-button" type="button" :disabled="busy" @click="removeGroup">删除审批组</button>
  </header>
  <form class="admin-form" @submit.prevent="save">
    <fieldset class="admin-form-content" :disabled="busy">
      <div class="admin-fields">
        <label>审批组标识<input v-model.trim="draft.groupId" :readonly="Boolean(group)" maxlength="64" required /></label>
        <label>名称<input v-model.trim="draft.name" maxlength="128" required /></label>
      </div>
      <label>说明<textarea v-model.trim="draft.description" maxlength="512" rows="3" /></label>
      <label class="admin-check"><input v-model="draft.enabled" type="checkbox" /> 启用审批组</label>
      <div class="admin-inline"><button class="primary-button" type="submit">{{ group ? '保存修改' : '创建审批组' }}</button></div>
    </fieldset>
  </form>
  <section v-if="group" class="admin-entry">
    <h3>组成员</h3>
    <p v-if="!members.length" class="section-note">暂无成员。</p>
    <ul v-else class="admin-members">
      <li v-for="member in members" :key="member.rlzy_id">
        <span>{{ member.name }} <small>{{ member.rlzy_id }} · {{ member.deptName || '—' }}</small></span>
        <button type="button" class="secondary-button" :disabled="busy" @click="removeMember(member)">移除</button>
      </li>
    </ul>
    <form class="admin-inline admin-compare" @submit.prevent="findCandidates">
      <label>查找人员<input v-model.trim="query" type="search" maxlength="300" placeholder="姓名或工号" required /></label>
      <button type="submit" class="secondary-button" :disabled="busy">搜索</button>
    </form>
    <p v-if="searched && !candidates.length" class="section-note">没有匹配人员。</p>
    <ul v-if="candidates.length" class="admin-members">
      <li v-for="candidate in candidates" :key="candidate.rlzy_id">
        <span>{{ candidate.name }} <small>{{ candidate.rlzy_id }} · {{ candidate.deptName || '—' }}</small></span>
        <button type="button" class="secondary-button" :disabled="busy || members.some(member => member.rlzy_id === candidate.rlzy_id)"
                @click="addMember(candidate)">加入审批组</button>
      </li>
    </ul>
  </section>
</template>
