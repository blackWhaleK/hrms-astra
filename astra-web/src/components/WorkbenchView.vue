<script setup>
import { computed, ref } from 'vue'

const props = defineProps({
  activeView: { type: Object, required: true },
  agents: { type: Array, required: true },
  pendingApprovals: { type: Number, required: true },
})

const selectedAgentId = ref('')
const selectedAgent = computed(() =>
  props.agents.find(agent => agent.agentId === selectedAgentId.value) ?? props.agents[0],
)

const cards = [
  { name: '助手与提示词', detail: '管理 Agent、提示词和发布版本' },
  { name: '插件与工具', detail: '管理插件、声明式工具和 Skill' },
  { name: '审批与对账', detail: '管理审批组、路由规则和未知结果对账' },
]
</script>

<template>
  <template v-if="activeView.key === 'chat'">
    <div class="section-heading">
      <h2>可用助手</h2>
      <span v-if="agents.length" class="section-note">{{ agents.length }} 个</span>
    </div>
    <p v-if="!agents.length" class="surface empty">当前身份没有可用助手。</p>
    <div v-else class="agent-grid">
      <button
        v-for="(agent, index) in agents"
        :key="agent.agentId"
        type="button"
        class="agent-card surface"
        :aria-pressed="selectedAgent?.agentId === agent.agentId"
        @click="selectedAgentId = agent.agentId"
      >
        <span class="agent-icon" :data-color="index % 3" aria-hidden="true">{{ agent.name.slice(0, 1) }}</span>
        <span class="agent-version">v{{ agent.activeRevision }}</span>
        <strong>{{ agent.name }}</strong>
        <span v-if="agent.description" class="agent-description">{{ agent.description }}</span>
      </button>
    </div>
    <section v-if="selectedAgent" class="surface current-agent" aria-label="当前助手">
      <div class="current-dot" aria-hidden="true"></div>
      <div>
        <span class="section-note">当前助手</span>
        <strong>{{ selectedAgent.name }}</strong>
      </div>
      <span class="agent-version">生效版本 v{{ selectedAgent.activeRevision }}</span>
    </section>
  </template>

  <section v-else-if="activeView.key === 'approvals'" class="surface approvals-overview">
    <div>
      <h2>待办审批</h2>
      <p class="section-note">当前身份可处理的审批</p>
    </div>
    <strong aria-live="polite">{{ pendingApprovals }}</strong>
  </section>

  <section v-else-if="activeView.key === 'trace'" class="surface empty">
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
