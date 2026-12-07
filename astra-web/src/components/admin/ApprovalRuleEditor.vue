<script setup>
import { ref } from 'vue'
import { adminPath } from '../../admin.js'

const props = defineProps({
  api: { type: Function, required: true },
  rule: { type: Object, default: null },
  groups: { type: Array, required: true },
  busy: Boolean,
  run: { type: Function, required: true },
})
const emit = defineEmits(['saved', 'deleted'])
const draft = ref(props.rule ? { ...props.rule } : {
  ruleId: '', groupId: '', priority: 100, expiresInHours: 24,
  agentId: '', toolName: '', requesterDeptId: '', forbidSelfApproval: true, enabled: true,
})
const path = () => adminPath('approval-rules', props.rule?.ruleId)

function save() {
  props.run(async () => {
    const body = {
      ...draft.value, agentId: draft.value.agentId || null, toolName: draft.value.toolName || null,
      requesterDeptId: draft.value.requesterDeptId || null,
    }
    const saved = await props.api(path(), { method: props.rule ? 'PUT' : 'POST', body })
    emit('saved', saved)
  }, '路由规则已保存。')
}

function removeRule() {
  if (!window.confirm('删除路由规则「' + props.rule.ruleId + '」？')) return
  props.run(async () => {
    await props.api(path(), { method: 'DELETE' })
    emit('deleted', props.rule.ruleId)
  }, '路由规则已删除。')
}
</script>

<template>
  <header class="admin-heading">
    <h2>{{ rule?.ruleId || '新建路由规则' }}</h2>
    <button v-if="rule" class="secondary-button" type="button" :disabled="busy" @click="removeRule">删除规则</button>
  </header>
  <form class="admin-form" @submit.prevent="save">
    <fieldset class="admin-form-content" :disabled="busy">
      <div class="admin-fields">
        <label>规则标识<input v-model.trim="draft.ruleId" :readonly="Boolean(rule)" maxlength="64" required /></label>
        <label>审批组
          <select v-model="draft.groupId" required>
            <option value="" disabled>选择审批组</option>
            <option v-for="group in groups" :key="group.groupId" :value="group.groupId">{{ group.name }}</option>
          </select>
        </label>
        <label>Agent 标识<input v-model.trim="draft.agentId" maxlength="64" placeholder="留空匹配全部" /></label>
        <label>工具名<input v-model.trim="draft.toolName" maxlength="64" placeholder="留空匹配全部" /></label>
        <label>申请部门<input v-model.trim="draft.requesterDeptId" maxlength="64" placeholder="留空匹配全部" /></label>
        <label>优先级<input v-model.number="draft.priority" type="number" step="1" required /></label>
        <label>有效期（小时）<input v-model.number="draft.expiresInHours" type="number" step="1" min="1" required /></label>
      </div>
      <p class="section-note">先匹配条件更具体的规则。具体程度相同时，优先级数字越小越先应用。</p>
      <div class="admin-inline">
        <label class="admin-check"><input v-model="draft.enabled" type="checkbox" /> 启用规则</label>
        <label class="admin-check"><input v-model="draft.forbidSelfApproval" type="checkbox" /> 禁止自批</label>
      </div>
      <div class="admin-inline"><button class="primary-button" type="submit">{{ rule ? '保存修改' : '创建规则' }}</button></div>
    </fieldset>
  </form>
</template>
