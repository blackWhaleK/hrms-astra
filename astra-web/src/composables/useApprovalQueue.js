import { onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { createApi } from '../api.js'
import { approvalAnswer, approvalError } from '../approvalActions.js'

const PAGE_SIZE = 25

export function useApprovalQueue(rlzyId, onAction) {
  const api = createApi(rlzyId)
  const lifetime = new AbortController()
  const queue = ref('PENDING')
  const items = shallowRef([])
  const loading = ref(false)
  const answering = ref('')
  const loadError = ref('')
  const actionError = ref('')
  const feedback = ref('')
  const page = ref(0)
  const hasNext = ref(false)
  let listRequest

  async function refresh() {
    if (lifetime.signal.aborted) return
    listRequest?.abort()
    const active = new AbortController()
    listRequest = active
    loading.value = true
    loadError.value = ''
    const query = new URLSearchParams({ status: queue.value, limit: PAGE_SIZE + 1, offset: page.value * PAGE_SIZE })
    try {
      const rows = await api('/approvals?' + query, { signal: active.signal })
      if (active.signal.aborted) return
      items.value = rows.slice(0, PAGE_SIZE)
      hasNext.value = rows.length > PAGE_SIZE
    } catch {
      if (active.signal.aborted) return
      items.value = []
      hasNext.value = false
      loadError.value = '审批列表加载失败，请重试。'
    } finally {
      if (listRequest === active) {
        listRequest = undefined
        loading.value = false
      }
    }
  }

  function clearList() {
    items.value = []
    hasNext.value = false
    feedback.value = ''
    actionError.value = ''
  }

  function choose(status) {
    if (answering.value || status === queue.value) return
    queue.value = status
    page.value = 0
    clearList()
    refresh()
  }

  function showPage(index) {
    if (loading.value || answering.value || index < 0 || (index > page.value && !hasNext.value)) return
    page.value = index
    clearList()
    refresh()
  }

  async function answer(item, approve, reason) {
    if (answering.value || loading.value || queue.value !== 'PENDING') return
    const { signal } = lifetime
    answering.value = item.decisionId
    actionError.value = ''
    feedback.value = ''
    try {
      await api('/approvals/' + encodeURIComponent(item.decisionId) + '/answer', {
        method: 'POST', body: approvalAnswer(item, approve, reason), signal,
      })
      if (!signal.aborted) feedback.value = approve ? '已同意申请。' : '已驳回申请。'
    } catch (failure) {
      if (!signal.aborted) actionError.value = approvalError(failure)
    } finally {
      if (!signal.aborted) {
        if (page.value > 0) items.value = []
        page.value = 0
        await refresh()
        if (!signal.aborted) onAction()
      }
      answering.value = ''
    }
  }

  onMounted(refresh)
  onBeforeUnmount(() => {
    lifetime.abort()
    listRequest?.abort()
  })

  return { queue, items, page, hasNext, loading, answering, loadError, actionError, feedback, refresh, choose, showPage, answer }
}
