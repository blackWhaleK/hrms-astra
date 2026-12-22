<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { createApi } from '../api.js'
import { chatHref } from '../sessionRoutes.js'
import ChatSession from './ChatSession.vue'

const props = defineProps({
  agents: { type: Array, required: true },
  rlzyId: { type: String, required: true },
  clientId: { type: String, required: true },
  selection: { type: Object, required: true },
  embedded: { type: Boolean, default: false },
})
const PAGE_SIZE = 50
const api = createApi(props.rlzyId)
const lifetime = new AbortController()
const { signal } = lifetime
const sessions = shallowRef([])
const agentId = ref(props.agents[0]?.agentId ?? '')
const title = ref('')
const loading = ref(false)
const creating = ref(false)
const more = ref(false)
const historyError = ref('')
const createError = ref('')
const agentNames = computed(() => new Map(props.agents.map(agent => [agent.agentId, agent.name])))
let offset = 0

async function loadHistory() {
  if (loading.value || creating.value) return
  loading.value = true
  historyError.value = ''
  try {
    const page = await api('/sessions?' + new URLSearchParams({ limit: PAGE_SIZE, offset }), { signal })
    if (signal.aborted) return
    const unique = new Map(sessions.value.map(session => [session.sessionKey, session]))
    for (const session of page) unique.set(session.sessionKey, session)
    sessions.value = [...unique.values()]
    offset += page.length
    more.value = page.length === PAGE_SIZE
  } catch {
    if (!signal.aborted) historyError.value = '历史会话加载失败。'
  } finally {
    loading.value = false
  }
}

async function createSession() {
  if (creating.value || loading.value || !agentId.value) return
  creating.value = true
  createError.value = ''
  try {
    const created = await api('/sessions', {
      method: 'POST',
      body: { agentId: agentId.value, title: title.value.trim() || undefined },
      signal,
    })
    if (signal.aborted) return
    if (!sessions.value.some(session => session.sessionKey === created.sessionKey)) {
      sessions.value = [created, ...sessions.value]
      // 服务器的下一页也从新插入的会话之后计数。
      if (offset > 0) offset++
    }
    title.value = ''
    window.location.hash = chatHref(created)
  } catch {
    if (!signal.aborted) createError.value = '新建会话失败，请重试。'
  } finally {
    creating.value = false
  }
}

onMounted(loadHistory)
onBeforeUnmount(() => lifetime.abort())
</script>

<template>
  <div class="chat-layout">
    <aside class="surface chat-rail" aria-label="会话管理">
      <form v-if="agents.length" class="chat-create" @submit.prevent="createSession">
        <label>
          <span>场景</span>
          <select v-model="agentId">
            <option v-for="agent in agents" :key="agent.agentId" :value="agent.agentId">{{ agent.name }}</option>
          </select>
        </label>
        <input v-model="title" aria-label="会话标题" placeholder="会话标题（选填）" maxlength="256">
        <button class="primary-button" :disabled="creating || loading || !agentId">
          {{ creating ? '正在新建…' : '新建会话' }}
        </button>
        <p v-if="createError" class="form-error" role="alert">{{ createError }}</p>
      </form>
      <p v-else class="section-note">当前身份没有可用场景。</p>

      <nav class="session-nav" aria-label="历史会话">
        <h2>历史会话</h2>
        <p v-if="!sessions.length && !loading && !historyError" class="section-note">暂无会话</p>
        <ul v-if="sessions.length" class="session-links">
          <li v-for="session in sessions" :key="session.sessionKey">
            <a :href="chatHref(session)" :aria-current="session.sessionKey === selection.sessionKey ? 'page' : undefined">
              <strong>{{ session.title }}</strong>
              <small>场景 · {{ agentNames.get(session.agentId) ?? session.agentId }}</small>
            </a>
          </li>
        </ul>
        <p v-if="loading" class="section-note" role="status">正在加载会话…</p>
        <div v-if="historyError" class="inline-controls">
          <span class="form-error" role="alert">{{ historyError }}</span>
          <button type="button" class="secondary-button" @click="loadHistory">重试</button>
        </div>
        <button v-else-if="more && !loading" type="button" class="secondary-button" @click="loadHistory">加载更多</button>
      </nav>
    </aside>

    <ChatSession
      v-if="selection.sessionKey"
      :key="selection.sessionKey"
      :session-key="selection.sessionKey"
      :decision-id="selection.decisionId"
      :rlzy-id="rlzyId"
      :client-id="clientId"
      :embedded="embedded"
      :agent-names="agentNames"
    />
    <section v-else class="surface chat-empty">
      <h2>开始一段对话</h2>
      <p>新建会话，或从历史会话继续。</p>
    </section>
  </div>
</template>
