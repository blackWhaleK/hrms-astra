<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { createApi } from '../api.js'
import { traceHref } from '../sessionRoutes.js'
import TraceSession from './TraceSession.vue'

const props = defineProps({
  rlzyId: { type: String, required: true },
  sessionKey: { type: String, default: '' },
})
const PAGE_SIZE = 50
const api = createApi(props.rlzyId)
const controller = new AbortController()
const sessions = shallowRef([])
const loading = ref(false)
const failed = ref(false)
const more = ref(false)
const selected = computed(() => sessions.value.find(session => session.sessionKey === props.sessionKey))
let offset = 0

async function loadSessions() {
  if (loading.value) return
  loading.value = true
  failed.value = false
  const query = new URLSearchParams({ limit: PAGE_SIZE, offset })
  try {
    const page = await api('/sessions?' + query, { signal: controller.signal })
    if (controller.signal.aborted) return
    const unique = new Map(sessions.value.map(session => [session.sessionKey, session]))
    for (const session of page) unique.set(session.sessionKey, session)
    sessions.value = [...unique.values()]
    offset += page.length
    more.value = page.length === PAGE_SIZE
  } catch {
    if (!controller.signal.aborted) failed.value = true
  } finally {
    loading.value = false
  }
}

function selectSession(value) {
  window.location.hash = traceHref(value)
}

onMounted(loadSessions)
onBeforeUnmount(() => controller.abort())
</script>

<template>
  <section class="trace-page">
    <div class="surface trace-toolbar">
      <label for="trace-session-list">本人会话</label>
      <select id="trace-session-list" :value="sessionKey" @change="selectSession($event.target.value)">
        <option value="">选择历史会话</option>
        <option v-if="sessionKey && !selected" :value="sessionKey">当前选中的会话</option>
        <option v-for="session in sessions" :key="session.sessionKey" :value="session.sessionKey">
          {{ session.title }} · 场景 {{ session.agentId }}
        </option>
      </select>
      <span v-if="loading" class="section-note" role="status">正在加载会话…</span>
      <template v-else-if="failed">
        <span class="form-error" role="alert">历史会话加载失败。</span>
        <button type="button" class="secondary-button" @click="loadSessions">重试</button>
      </template>
      <button v-else-if="more" type="button" class="secondary-button" @click="loadSessions">加载更多会话</button>
    </div>
    <TraceSession v-if="sessionKey" :key="sessionKey" :session-key="sessionKey" :rlzy-id="rlzyId" :title="selected?.title" />
    <p v-else class="surface empty">选择要检视的会话。</p>
  </section>
</template>
