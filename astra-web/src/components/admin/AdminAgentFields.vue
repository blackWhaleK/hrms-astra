<script setup>
defineProps({ choices: { type: Object, required: true } })
const draft = defineModel({ type: Object, required: true })
</script>

<template>
  <label>场景人设提示词<textarea v-model="draft.persona" class="admin-code" required rows="9" maxlength="65536" /></label>
  <div class="admin-fields">
    <label>主模型<input v-model.trim="draft.primaryModel" required maxlength="128" /></label>
    <label>每回合最大步骤数<input v-model.number="draft.maxSteps" type="number" min="1" step="1" required /></label>
  </div>
  <label class="admin-check"><input v-model="draft.streaming" type="checkbox" /> 启用模型流式响应</label>
  <p class="section-note">运行时生效参数为 primaryModel、maxSteps、streaming。V1 预留的 contextWindow、maxTokensPerTurn、fastModel、compactionModel 随版本快照保留，暂未启用。</p>
  <fieldset>
    <legend>绑定工具</legend>
    <details v-for="group in choices.tools" :key="group.name" class="admin-detail" :open="group.tools.some(tool => draft.tools.includes(tool.id))">
      <summary>{{ group.name }} <small>{{ group.tools.length }} 项</small></summary>
      <label v-for="tool in group.tools" :key="tool.id" class="admin-check">
        <input v-model="draft.tools" type="checkbox" :value="tool.id" :disabled="!tool.enabled && !draft.tools.includes(tool.id)" />
        <span>{{ tool.name }}<small v-if="!tool.enabled"> · 不可绑定</small><small v-if="tool.outward"> · 需审批</small></span>
      </label>
    </details>
    <p v-if="!choices.tools.length" class="section-note">暂无工具可供选择。</p>
  </fieldset>
  <fieldset>
    <legend>绑定 Skill</legend>
    <label v-for="skill in choices.skills" :key="skill.id" class="admin-check">
      <input v-model="draft.skills" type="checkbox" :value="skill.id"
             :disabled="!skill.enabled && !draft.skills.includes(skill.id)" />
      <span>{{ skill.name }} <small>{{ skill.enabled ? 'v' + skill.activeRevision : '不可绑定' }}</small></span>
    </label>
    <p v-if="!choices.skills.length" class="section-note">暂无已发布 Skill。</p>
  </fieldset>
</template>
