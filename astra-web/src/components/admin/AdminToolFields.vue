<script setup>
import { ROLES } from '../../admin.js'
import KeyValueEditor from './KeyValueEditor.vue'

const draft = defineModel({ type: Object, required: true })
const masks = [['PHONE', '手机号'], ['IDENTITY_NUMBER', '身份证号']]
let nextId = 0

function changeRisk(event) {
  const readOnly = event.target.value === 'read'
  draft.value.meta.readOnly = readOnly
  draft.value.meta.outward = !readOnly
  draft.value.meta.replay = readOnly ? 'SAFE' : 'IDEMPOTENT'
  if (!readOnly) draft.value.http.method = 'POST'
}

function add(list, value) {
  list.push({ id: 'new-' + nextId++, key: '', value })
}
</script>

<template>
  <label>工具描述<textarea v-model="draft.description" required rows="3" maxlength="4096" /></label>
  <div class="admin-fields">
    <label>调用类型<select :value="draft.meta.readOnly ? 'read' : 'write'" @change="changeRisk">
      <option value="read">只读查询</option><option value="write">外部写入（需审批）</option>
    </select></label>
    <label>数据敏感级<select v-model="draft.meta.sensitivity"><option>L1</option><option>L2</option><option>L3</option></select></label>
    <label>HTTP 方法<select v-model="draft.http.method" :disabled="!draft.meta.readOnly">
      <option>GET</option><option>POST</option>
    </select></label>
    <label>工具披露<select v-model="draft.meta.deferLoading">
      <option value="AUTO">自动</option><option :value="false">始终披露</option><option :value="true">按需披露</option>
    </select></label>
  </div>
  <label>受控数据源路径模板<input v-model.trim="draft.http.pathTemplate" required placeholder="/internal/api/…" /></label>
  <fieldset>
    <legend>可用角色</legend>
    <div class="admin-inline">
      <label v-for="role in ROLES" :key="role" class="admin-check"><input v-model="draft.meta.requiredRoles" :value="role" type="checkbox" /> {{ role }}</label>
    </div>
  </fieldset>
  <label>入参 JSON Schema<textarea v-model="draft.schemaText" class="admin-code" rows="7" required spellcheck="false" /></label>
  <KeyValueEditor :rows="draft.queryRows" heading="查询参数" @add="add(draft.queryRows, '')"
                  @remove="index => draft.queryRows.splice(index, 1)" />
  <label v-if="draft.http.method === 'POST'">Body JSON 模板<textarea v-model="draft.bodyText" class="admin-code" rows="5" spellcheck="false" /></label>
  <label>响应提取路径<input v-model.trim="draft.http.responseJsonPath" required placeholder="$.data" /></label>
  <KeyValueEditor :rows="draft.maskRows" heading="响应脱敏" :options="masks" @add="add(draft.maskRows, 'PHONE')"
                  @remove="index => draft.maskRows.splice(index, 1)" />
  <template v-if="!draft.meta.readOnly">
    <label>审批摘要模板<textarea v-model="draft.http.summaryTemplate" class="admin-code" rows="3" /></label>
    <div class="admin-fields">
      <label>重放策略<select v-model="draft.meta.replay">
        <option value="IDEMPOTENT">幂等</option><option value="NEVER">禁止重放</option>
      </select></label>
      <label>参数错误上限<input v-model.number="draft.meta.invalidArgumentLimit" type="number" min="1" required /></label>
    </div>
  </template>
</template>
