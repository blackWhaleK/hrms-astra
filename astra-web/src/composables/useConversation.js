import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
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
  const answering = ref(false)
  const decisionSeq = ref(0)
  const question = computed(() => timeline.value?.entries.findLast(entry =>
    entry.kind === 'questionCard' && entry.status === 'PENDING'))
  const syncingDecision = computed(() => decisionSeq.value > (timeline.value?.headSeq ?? 0))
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
        // SSE 可能先于带问题详情的投影到达，此时不能按普通审批挂起排队。
        if (event.type === 'decision/state' || event.type === 'turn/end') decisionSeq.value = event.seq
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

  async function answer(card, response) {
    if (answering.value || question.value?.decisionId !== card.decisionId) throw new Error('提问已变化')
    answering.value = true
    try {
      const url = path + '/questions/' + encodeURIComponent(card.decisionId) + '/answer'
      const result = await api(url, { method: 'POST', body: { ...response, expectedRevision: card.revision }, signal })
      // 响应和 SSE 顺序不固定。原卡未更新时先锁住它，重复提交仍由服务端按修订拒绝。
      if (question.value?.decisionId === card.decisionId) {
        decisionSeq.value = Math.max(decisionSeq.value, timeline.value.headSeq + 1)
        wantedSeq = Math.max(wantedSeq, decisionSeq.value)
      }
      return result
    } finally {
      answering.value = false
      queueRefresh(0)
    }
  }

  async function send(command, { retry = false } = {}) {
    // 断线或尚未收到挂起事件时，发送运行中的消息前重新确认决策，不能将自由回答送入 inbox。
    if (retry || runState.value !== 'IDLE' || status.value !== 'connected' || command.kind === 'FOLLOW_UP') {
      const next = await readTimeline()
      if (!signal.aborted) applySnapshot(next)
    }
    if (question.value) {
      // 上一条消息可能已成功触发提问。重试原命令不能替用户作答。
      if (retry || !command.text) throw new Error('需要本人作答')
      await answer(question.value, { action: 'ANSWER', freeText: command.text })
      return { answered: true }
    }
    if (syncingDecision.value) throw new Error('等待时间轴同步')
    return api(path + '/messages', { method: 'POST', body: command, signal })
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
    send, question, answer, answering, syncingDecision,
    cancel: () => api(path + '/cancel', { method: 'POST', signal }),
  }
}
