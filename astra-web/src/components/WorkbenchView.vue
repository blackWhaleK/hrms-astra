<script setup>
const cards = [
  { name: '助手与提示词', detail: '管理 Agent、提示词和发布版本' },
  { name: '插件与工具', detail: '管理插件、声明式工具和 Skill' },
  { name: '审批与对账', detail: '管理审批组、路由规则和未知结果对账' },
]
</script>

<template>
  <ul class="admin-grid">
    <li v-for="card in cards" :key="card.name" class="surface">
      <h2>{{ card.name }}</h2>
      <p>{{ card.detail }}</p>
    </li>
  </ul>
</template>
