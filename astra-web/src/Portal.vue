<script setup>
import { computed, defineAsyncComponent, onMounted, onBeforeUnmount, provide, ref, shallowRef, watch } from 'vue'
import WorkspaceDrawer from './components/WorkspaceDrawer.vue'
import { workspaceKey, useWorkspaceFiles } from './composables/useWorkspaceFiles.js'
import { useSessionHistory } from './composables/useSessionHistory.js'
import { chatHref, traceHref } from './sessionRoutes.js'
import PortalSidebar from './components/PortalSidebar.vue'
import SessionSearch from './components/SessionSearch.vue'
import AstraLogo from './components/AstraLogo.vue'
import AstraIcon from './components/AstraIcon.vue'
import ChatSession from './components/ChatSession.vue'
import { modelProviderKey, useModelProvider } from './composables/useModelProvider.js'
import ChatView from './components/ChatView.vue'
import ApprovalsView from './components/ApprovalsView.vue'
import IdentitySelect from './components/IdentitySelect.vue'
import TraceView from './components/TraceView.vue'
import { usePortalIdentity } from './composables/usePortalIdentity.js'
import { usePortalNavigation } from './composables/usePortalNavigation.js'
import { newCommandId } from './commandId.js'

const WorkbenchView = defineAsyncComponent(() => import('./components/WorkbenchView.vue'))

const {
  embedded, profile, choices, status, streamStatus, pendingApprovals, switcherVisible, retry, selectIdentity,
  refreshPendingApprovals,
} = usePortalIdentity()
const { activeView, selection, traceSessionKey, adminPage, clearSessionSelection } = usePortalNavigation(embedded, profile)
provide(modelProviderKey, useModelProvider(profile))
const workspace = useWorkspaceFiles(profile)
provide(workspaceKey, workspace)
const clientId = newCommandId()

function switchIdentity(rlzyId) {
  clearSessionSelection()
  selectIdentity(rlzyId)
}

const notices = {
  loading: ['正在核验身份', '正在连接人事工作台。'],
  choose: ['选择开发身份', '选择一名模拟员工进入工作台。'],
  'missing-embedded': ['嵌入链接缺少身份', '请从 HRMS 重新打开工作台，确认链接包含 rlzy_id。'],
  'identity-mismatch': ['身份与入口不一致', '请从人事门户重新打开工作台。'],
  unauthorized: ['当前身份未授权', '请从 HRMS 门户进入，或使用包含有效 rlzy_id 的入口。'],
  unavailable: ['工作台暂不可用', '连接服务失败，请稍后重试。'],
}
const notice = computed(() => notices[status.value])
const history = useSessionHistory(profile)
const search = ref()
const collapsed = ref(false)
const drawer = ref(false)
const narrow = window.matchMedia('(width < 950px)')
const agentId = ref('')
const summary = shallowRef(null)
const draftKey = ref(0)
const starting = ref(false)
const agents = computed(() => profile.value?.agents ?? [])
const agentNames = computed(() => new Map(agents.value.map(agent => [agent.agentId, agent.name])))
const tracing = computed(() => activeView.value.key === 'trace')
const current = computed(() => tracing.value ? traceSessionKey.value : selection.value.sessionKey)
const chatLoaded = ref(false)

const scene = computed(() => summary.value?.agentId ?? agentId.value)
const title = computed(() => {
  if (activeView.value.key !== 'chat' && !tracing.value) return activeView.value.title
  if (!current.value) return tracing.value ? '执行轨迹' : '新对话'
  return summary.value?.title ?? activeView.value.title
})

watch(profile, value => {
  agentId.value = value?.agents?.[0]?.agentId ?? ''
  drawer.value = false
}, { immediate: true })
watch([current, profile], () => {
  summary.value = null
  chatLoaded.value = false
})
watch([current, activeView, profile], () => {
  drawer.value = false
  starting.value = false
})

function onChatLoaded(value) {
  summary.value = value
  chatLoaded.value = true
}

function toggleSidebar() {
  if (narrow.matches) drawer.value = !drawer.value
  else collapsed.value = !collapsed.value
}

function start(id = scene.value) {
  agentId.value = agentNames.value.has(id) ? id : agents.value[0]?.agentId ?? ''
  starting.value = false
  draftKey.value++
  drawer.value = false
  window.location.hash = '#/chat'
}

function chooseScene(agent) {
  drawer.value = false
  if (current.value || starting.value) {
    if (agent.agentId === scene.value) return
    if (!window.confirm('当前会话的场景已锁定。是否开启“' + agent.name + '”新对话？')) return
    start(agent.agentId)
    return
  }
  agentId.value = agent.agentId
  window.location.hash = '#/chat'
}

function openSearch() {
  drawer.value = false
  search.value.open()
}

function openFiles() {
  drawer.value = false
  workspace.browse()
}

function shortcut(event) {
  if (!profile.value || event.isComposing || document.querySelector('dialog[open]')) return
  if (event.key === 'Escape') drawer.value = false
  if (!event.metaKey && !event.ctrlKey) return
  const key = event.key.toLowerCase()
  if (key === 'k') {
    event.preventDefault()
    openSearch()
  } else if (event.shiftKey && key === 'o') {
    event.preventDefault()
    start()
  }
}

onMounted(() => window.addEventListener('keydown', shortcut))
onBeforeUnmount(() => window.removeEventListener('keydown', shortcut))
</script>

<template>
  <div class="workbench" :class="{ embedded, collapsed, 'drawer-open': drawer }">
    <template v-if="profile">
      <WorkspaceDrawer :key="profile.rlzy_id" :rlzy-id="profile.rlzy_id" />
      <SessionSearch ref="search" :tracing="tracing" :key="'search-' + profile.rlzy_id" :history="history" :current="current" />
      <button v-if="drawer" class="sidebar-backdrop" aria-label="关闭侧栏" @click="drawer = false"></button>
      <PortalSidebar v-if="!embedded" :profile="profile" :history="history" :current="current" :agent-id="scene"
                     :view="activeView.key" :switcher-visible="switcherVisible" :pending-approvals="pendingApprovals"
                     :stream-status="streamStatus" @identity="switchIdentity" @collapse="toggleSidebar"
                     @new="start()" @search="openSearch" @files="openFiles" @scene="chooseScene" @navigate="drawer = false" />
    </template>
    <main id="workbench-content" class="content">
      <template v-if="profile">
        <header class="topbar">
          <template v-if="embedded">
            <AstraLogo :size="23" /><strong class="grow">Astra</strong>
          </template>
          <template v-else>
            <button class="icon-button restore" aria-label="展开侧栏" @click="toggleSidebar"><AstraIcon name="panel" /></button>
            <strong class="grow truncate">{{ title }}</strong>
            <template v-if="current">
              <nav class="session-switch" aria-label="会话视图">
                <a :href="chatHref({ sessionKey: current })" :aria-current="!tracing ? 'page' : undefined">
                  <AstraIcon name="chat" :size="15" />对话
                </a>
                <a :href="traceHref(current)" :aria-current="tracing ? 'page' : undefined">
                  <AstraIcon name="trace" :size="15" />轨迹
                </a>
              </nav>
              <span class="session-divider"></span>
            </template>
          </template>
          <button class="top-action" aria-label="我的文件" title="我的文件" @click="openFiles">
            <AstraIcon name="folder" /><span v-if="!embedded">我的文件</span>
          </button>
          <template v-if="embedded">
            <button class="icon-button" aria-label="搜索会话" title="搜索会话" @click="openSearch"><AstraIcon name="search" /></button>
            <button class="icon-button" aria-label="新对话" title="新对话" @click="start()"><AstraIcon name="edit" /></button>
          </template>
        </header>
        <template v-if="activeView.key === 'chat' || tracing">
          <ChatSession v-if="current && (!tracing || chatLoaded)" :key="profile.rlzy_id + ':' + current"
                       :inactive="tracing" :session-key="current"
                       :decision-id="selection.decisionId" :rlzy-id="profile.rlzy_id" :client-id="clientId"
                       :agent-names="agentNames" :agents="agents" @loaded="onChatLoaded" @scene="chooseScene" />
          <TraceView v-if="tracing" :key="profile.rlzy_id" :session-key="current" :rlzy-id="profile.rlzy_id"
                     :summary="summary" :agent-names="agentNames" @loaded="summary = $event" @search="openSearch" />
          <ChatView v-else-if="!current" :key="draftKey" :profile="profile" :agent-id="agentId" :client-id="clientId"
                    @starting="starting = $event" @created="history.remember" @scene="chooseScene" />
        </template>
        <div v-else class="page-scroll">
          <ApprovalsView
            v-if="activeView.key === 'approvals'"
            :key="profile.rlzy_id"
            :rlzy-id="profile.rlzy_id"
            :pending-approvals="pendingApprovals"
            :stream-status="streamStatus"
            @changed="refreshPendingApprovals"
          />
          <WorkbenchView
            v-else-if="activeView.key === 'admin' && !embedded && profile.roles?.includes('ADMIN')"
            :key="profile.rlzy_id" :rlzy-id="profile.rlzy_id" :section="adminPage"
          />
        </div>
      </template>

      <section v-else class="surface access-state" aria-labelledby="access-title">
        <div v-if="status === 'loading'" class="loading-indicator" aria-hidden="true"></div>
        <h1 id="access-title">{{ notice?.[0] }}</h1>
        <p role="status">{{ notice?.[1] }}</p>
        <IdentitySelect v-if="status === 'choose'" label="开发身份" :identities="choices" @select="selectIdentity" />
        <button v-if="status === 'unavailable' || status === 'unauthorized'" class="primary-button" type="button" @click="retry">
          重试身份校验
        </button>
      </section>
    </main>
  </div>
</template>
