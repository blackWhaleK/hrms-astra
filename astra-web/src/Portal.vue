<script setup>
import { computed, defineAsyncComponent, provide } from 'vue'
import WorkspaceDrawer from './components/WorkspaceDrawer.vue'
import { workspaceKey, useWorkspaceFiles } from './composables/useWorkspaceFiles.js'
import ModelSwitcher from './components/ModelSwitcher.vue'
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
const { views, activeView, selection, traceSessionKey, adminPage, clearSessionSelection } = usePortalNavigation(embedded, profile)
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
const streamLabel = computed(() => ({
  connecting: '正在连接',
  connected: '待办实时同步',
  reconnecting: '待办正在重连',
})[streamStatus.value])
</script>

<template>
  <div class="workbench" :class="{ embedded }">
    <aside v-if="!embedded" class="sidebar">
      <a class="brand" href="#/chat" aria-label="Astra 人事工作台首页">
        <span class="brand-logo" aria-hidden="true">A</span>
        <span class="brand-name">Astra <small>人事工作台</small></span>
      </a>

      <nav class="main-nav" aria-label="工作台导航">
        <a
          v-for="view in views"
          :key="view.key"
          :href="'#/' + view.key"
          :aria-current="view.key === activeView.key ? 'page' : undefined"
        >
          <span class="nav-icon" :data-icon="view.icon" aria-hidden="true"></span>
          <span>{{ view.label }}</span>
          <span v-if="view.key === 'approvals' && pendingApprovals > 0" class="nav-badge" aria-live="polite">
            <span class="sr-only">待办</span>{{ pendingApprovals }}
          </span>
        </a>
      </nav>
    </aside>

    <div class="workbench-body">
      <header v-if="!embedded" class="topbar">
        <div class="breadcrumb" aria-label="当前位置">
          <span>工作台</span><span aria-hidden="true">/</span><strong>{{ activeView.label }}</strong>
        </div>
        <div v-if="profile" class="topbar-tools">
          <button type="button" class="secondary-button" @click="workspace.browse()">我的文件</button>
          <ModelSwitcher />
          <span class="stream-status" :data-status="streamStatus" role="status">{{ streamLabel }}</span>
          <IdentitySelect
            v-if="switcherVisible"
            label="开发身份"
            :identities="profile.devSwitcher.identities"
            :selected="profile.rlzy_id"
            @select="switchIdentity"
          />
          <div class="profile">
            <span class="profile-initial" aria-hidden="true">{{ profile.name?.slice(0, 1) }}</span>
            <span class="profile-text">
              <strong>{{ profile.name }}</strong>
              <small>{{ profile.deptName || profile.rlzy_id }}</small>
            </span>
          </div>
        </div>
      </header>

      <main id="workbench-content" class="content">
        <template v-if="profile">
          <WorkspaceDrawer :key="profile.rlzy_id" :rlzy-id="profile.rlzy_id" />
          <div class="page-heading">
            <button v-if="embedded" type="button" class="secondary-button files-entry" @click="workspace.browse()">我的文件</button>
            <h1>{{ activeView.title }}</h1>
            <p v-if="embedded" class="section-note">{{ profile.name }}<template v-if="profile.deptName"> · {{ profile.deptName }}</template></p>
          </div>
          <ChatView
            v-if="activeView.key === 'chat'"
            :key="profile.rlzy_id"
            :agents="profile.agents ?? []"
            :rlzy-id="profile.rlzy_id"
            :client-id="clientId"
            :selection="selection"
            :embedded="embedded"
          />
          <ApprovalsView
            v-else-if="activeView.key === 'approvals'"
            :key="profile.rlzy_id"
            :rlzy-id="profile.rlzy_id"
            :pending-approvals="pendingApprovals"
            :stream-status="streamStatus"
            @changed="refreshPendingApprovals"
          />
          <TraceView
            v-else-if="activeView.key === 'trace'"
            :key="profile.rlzy_id"
            :session-key="traceSessionKey"
            :rlzy-id="profile.rlzy_id"
          />
          <WorkbenchView
            v-else-if="activeView.key === 'admin' && !embedded && profile.roles?.includes('ADMIN')"
            :key="profile.rlzy_id" :rlzy-id="profile.rlzy_id" :section="adminPage"
          />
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
  </div>
</template>
