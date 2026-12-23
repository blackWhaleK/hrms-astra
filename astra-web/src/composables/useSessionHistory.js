import { onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { createApi } from '../api.js'

const PAGE_SIZE = 50

export function useSessionHistory(profile) {
  const sessions = shallowRef([])
  const loading = ref(false)
  const more = ref(false)
  const failed = ref(false)
  let request

  async function load() {
    if (!profile.value || loading.value || !more.value) return
    request = new AbortController()
    const { signal } = request
    loading.value = true
    failed.value = false
    try {
      const query = new URLSearchParams({ limit: PAGE_SIZE, offset: sessions.value.length })
      const page = await createApi(profile.value.rlzy_id)('/sessions?' + query, { signal })
      if (signal.aborted) return
      const index = new Map(sessions.value.map(item => [item.sessionKey, item]))
      for (const item of page) index.set(item.sessionKey, item)
      // 列表按最近活动排序，跨页可能重叠。没有新增记录时停止自动翻页。
      more.value = page.length === PAGE_SIZE && index.size > sessions.value.length
      sessions.value = [...index.values()]
    } catch {
      if (!signal.aborted) failed.value = true
    } finally {
      if (!signal.aborted) loading.value = false
    }
  }

  function remember(session) {
    const remaining = sessions.value.filter(item => item.sessionKey !== session.sessionKey)
    sessions.value = [session, ...remaining]
  }

  // 目录只属于当前身份。切换时立即丢弃历史与未完成的分页请求。
  watch(profile, current => {
    request?.abort()
    sessions.value = []
    loading.value = false
    failed.value = false
    more.value = !!current
    if (current) load()
  }, { immediate: true, flush: 'sync' })
  onBeforeUnmount(() => request?.abort())
  return { sessions, loading, more, failed, load, remember }
}
