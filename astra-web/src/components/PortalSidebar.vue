<script setup>
import AstraIcon from './AstraIcon.vue'
import AstraLogo from './AstraLogo.vue'
import IdentitySelect from './IdentitySelect.vue'
import SessionList from './SessionList.vue'
import { sceneIcon } from '../scenes.js'

defineProps({
  profile: Object, history: Object, current: String, agentId: String, view: String,
  switcherVisible: Boolean, pendingApprovals: Number, streamStatus: String,
})
defineEmits(['collapse', 'new', 'search', 'files', 'scene', 'navigate', 'identity'])
const connections = { connecting: '正在连接', connected: '待办实时同步', reconnecting: '待办正在重连' }
</script>

<template>
  <aside class="sidebar" aria-label="工作台导航">
    <div class="brand">
      <AstraLogo /> Astra
      <button class="icon-button" aria-label="收起侧栏" @click="$emit('collapse')"><AstraIcon name="panel" /></button>
    </div>
    <nav class="main-nav">
      <button class="new-chat" @click="$emit('new')"><AstraIcon name="edit" />新对话<small>⇧ ⌘ O</small></button>
      <button @click="$emit('search')"><AstraIcon name="search" />搜索会话<small>⌘ K</small></button>
      <a href="#/approvals" :aria-current="view === 'approvals' ? 'page' : undefined" @click="$emit('navigate')">
        <AstraIcon name="check" />审批中心
        <small class="nav-badge" aria-live="polite"><span class="sr-only">待办</span>{{ pendingApprovals }}</small>
      </a>
      <button @click="$emit('files')"><AstraIcon name="folder" />我的文件</button>
      <h2>工作场景</h2>
      <button v-for="agent in profile.agents" :key="agent.agentId" :title="agent.name"
              :aria-pressed="(view === 'chat' || (view === 'trace' && !!current)) && agent.agentId === agentId" @click="$emit('scene', agent)">
        <AstraIcon :name="sceneIcon(agent.agentId)" /><span class="truncate">{{ agent.name }}</span>
      </button>
      <h2>最近会话</h2>
      <SessionList :tracing="view === 'trace'" :history="history" :current="current" @navigate="$emit('navigate')" />
    </nav>
    <footer class="profile">
      <IdentitySelect v-if="switcherVisible" label="开发身份" :identities="profile.devSwitcher.identities"
                      :selected="profile.rlzy_id" @select="$emit('identity', $event)" />
      <div class="profile-row">
        <span class="avatar" :data-status="streamStatus" :title="connections[streamStatus]">{{ profile.name?.slice(0, 1) }}</span>
        <div class="truncate">
          <strong>{{ profile.name }}</strong>
          <small class="truncate">{{ profile.deptName || profile.rlzy_id }}</small>
        </div>
        <a v-if="profile.roles.includes('ADMIN')" class="icon-button" href="#/admin" aria-label="管理后台"
           title="管理后台" @click="$emit('navigate')"><AstraIcon name="gear" /></a>
      </div>
      <small v-if="streamStatus !== 'connected'" role="status">{{ connections[streamStatus] }}</small>
    </footer>
  </aside>
</template>
