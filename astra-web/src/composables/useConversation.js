import { onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { createApi, sessionPath } from '../api.js'
import { appendDelta, changesTimeline, pendingPreviews } from '../conversation.js'
import { subscribeToSession } from '../sessionStream.js'

const UPDATE_DELAY_MS = 120
const RETRY_DELAY_MS = 1_000

export function useConversation(rlzyId, sessionKey) {
  const api = createApi(rlzyId)
  const path = sessionPath(sessionKey)
  const lifetime = new AbortController()
  const { signal } = lifetime
  const summary = shallowRef(null)
  const timeline = shallowRef(null)
  const previews = shallowRef(new Map())
  const runState = ref(null)
  const status = ref('connecting')
  const error = ref('')
  const forbidden = ref(false)
  const loading = ref(false)
  let stream
  let timer
  let refreshing = false
  let wantedSeq = 0
  let stateSeq = 0

  function updateRunState(seq, state) {
    if (seq < stateSeq) return
    stateSeq = seq
    runState.value = state
  }

  function applySnapshot(next) {
    if (next.sessionKey !== sessionKey || !Number.isSafeInteger(next.headSeq)) {
      throw new Error('会话时间轴响应无效')
    }
    if (next.headSeq < (timeline.value?.headSeq ?? 0)) return
    timeline.value = next
    updateRunState(next.headSeq, next.runState)
    previews.value = pendingPreviews(previews.value, next.headSeq)
    stream?.advanceToSnapshot(next.headSeq)
    error.value = ''
  }

  function queueRefresh(delay = UPDATE_DELAY_MS) {
    if (timer === undefined && !refreshing && !signal.aborted) {
      timer = setTimeout(() => {
        timer = undefined
        refreshTimeline()
      }, delay)
    }
  }

  async function refreshTimeline() {
    refreshing = true
    let retryDelay = UPDATE_DELAY_MS
    try {
      const next = await readTimeline()
      if (!signal.aborted) applySnapshot(next)
    } catch (failure) {
      if (signal.aborted) return
      if (denied(failure)) {
        stop()
        forbidden.value = true
        error.value = '当前身份无权查看此会话。'
        return
      }
      error.value = '时间轴同步中断，正在重试。'
      retryDelay = RETRY_DELAY_MS
    } finally {
      refreshing = false
      if (wantedSeq > (timeline.value?.headSeq ?? 0) || retryDelay === RETRY_DELAY_MS) queueRefresh(retryDelay)
    }
  }

  function open(headSeq) {
    stream = subscribeToSession({ path, sessionKey, rlzyId, after: headSeq }, {
      onStatus: value => { status.value = value },
      onLedger: event => {
        if (event.type === 'turn/start') updateRunState(event.seq, 'RUNNING')
        if (event.type === 'turn/end') {
          updateRunState(event.seq, event.data?.reason === 'parked' ? 'PARKED' : 'IDLE')
        }
        if (changesTimeline(event.type)) {
          wantedSeq = event.seq
          queueRefresh()
        }
      },
      onDelta: delta => {
        previews.value = appendDelta(previews.value, timeline.value.headSeq, delta)
      },
    })
  }

  function readTimeline() {
    return api(path + '/timeline', { signal })
  }

  function denied(failure) {
    return failure.status === 403 || failure.status === 401
  }

  async function load() {
    if (loading.value || signal.aborted || timeline.value) return
    loading.value = true
    error.value = ''
    try {
      const [session, snapshot] = await Promise.all([api(path, { signal }), readTimeline()])
      if (signal.aborted) return
      summary.value = session
      applySnapshot(snapshot)
      open(snapshot.headSeq)
    } catch (failure) {
      if (signal.aborted) return
      forbidden.value = denied(failure)
      error.value = forbidden.value ? '当前身份无权查看此会话。' : '会话加载失败，请重试。'
    } finally {
      loading.value = false
    }
  }

  function stop() {
    lifetime.abort()
    stream?.dispose()
    clearTimeout(timer)
    previews.value = new Map()
    timeline.value = null
    summary.value = null
    runState.value = null
  }

  onMounted(load)
  onBeforeUnmount(stop)

  return {
    summary, timeline, previews, runState, status, error, forbidden, loading, load,
    send: command => api(path + '/messages', { method: 'POST', body: command, signal }),
    cancel: () => api(path + '/cancel', { method: 'POST', signal }),
  }
}
