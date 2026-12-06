<script setup>
defineProps({
  activeView: { type: String, required: true },
})

const cards = [
  { name: '助手与提示词', detail: '管理 Agent、提示词和发布版本' },
  { name: '插件与工具', detail: '管理插件、声明式工具和 Skill' },
  { name: '审批与对账', detail: '管理审批组、路由规则和未知结果对账' },
]
</script>

<template>
  <section v-if="activeView === 'trace'" class="surface empty">
    <h2>会话审计</h2>
    <p>当前没有选中的会话。</p>
  </section>

  <ul v-else class="admin-grid">
    <li v-for="card in cards" :key="card.name" class="surface">
      <h2>{{ card.name }}</h2>
      <p>{{ card.detail }}</p>
    </li>
  </ul>
</template>
