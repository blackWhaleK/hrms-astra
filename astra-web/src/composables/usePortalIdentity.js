import { computed, onMounted, onUnmounted, ref, shallowRef } from 'vue'
import { subscribeToApprovals } from '../approvalStream.js'
import { initialIdentity, isDevelopmentPortal, normalizeRlzyId, parseEntry, showDevelopmentSwitcher } from '../portal.js'
import { loadPortalSession } from '../portalSession.js'

const IDENTITY_STORAGE_KEY = 'astra.dev.rlzy_id'
const NOOP = () => {}

function readRememberedIdentity() {
  try {
    return window.localStorage.getItem(IDENTITY_STORAGE_KEY)
  } catch {
    return ''
  }
}

function rememberIdentity(rlzyId) {
  try {
    window.localStorage.setItem(IDENTITY_STORAGE_KEY, rlzyId)
  } catch {
    // 浏览器关闭本地存储时，已选身份仍能在当前页面使用。
  }
  const url = new URL(window.location.href)
  url.searchParams.delete('rlzy_id')
  window.history.replaceState(window.history.state, '', url)
}

export function usePortalIdentity() {
  const entry = parseEntry(window.location.search)
  const development = isDevelopmentPortal(entry.embedded, import.meta.env.DEV, window.location.hostname)
  const profile = shallowRef(null)
  const choices = shallowRef([])
  const status = ref('loading')
  const streamStatus = ref('connecting')
  const pendingApprovals = ref(0)
  const switcherVisible = computed(() => showDevelopmentSwitcher(development, profile.value))
  let request
  let stopStream = NOOP
  let attempt = initialAttempt(entry)

  function initialAttempt(currentEntry) {
    const candidate = initialIdentity(currentEntry, development ? readRememberedIdentity : () => '')
    return { candidate, remembered: Boolean(candidate && !currentEntry.rlzy_id) }
  }

  function clearSession() {
    request?.abort()
    stopStream()
    stopStream = NOOP
    profile.value = null
    choices.value = []
    pendingApprovals.value = 0
    streamStatus.value = 'connecting'
  }

  async function refresh() {
    clearSession()
    status.value = 'loading'
    const active = new AbortController()
    request = active
    try {
      const result = await loadPortalSession({
        embedded: entry.embedded,
        ...attempt,
        development,
        signal: active.signal,
      })
      if (active.signal.aborted) return
      status.value = result.kind
      if (result.kind === 'choose') choices.value = result.identities
      if (result.kind !== 'ready') return

      const identity = result.profile
      profile.value = identity
      pendingApprovals.value = identity.pendingApprovals ?? 0
      if (attempt.verifyCandidate) rememberIdentity(identity.rlzy_id)
      stopStream = subscribeToApprovals(identity.rlzy_id, {
        onCount: count => { pendingApprovals.value = count },
        onStatus: value => { streamStatus.value = value },
      })
    } catch {
      if (!active.signal.aborted) status.value = 'unavailable'
    }
  }

  function selectIdentity(value) {
    const rlzyId = normalizeRlzyId(value)
    const options = switcherVisible.value ? profile.value.devSwitcher.identities : choices.value
    if (!development || !options?.some(option => option.rlzy_id === rlzyId)) return
    if (profile.value?.rlzy_id === rlzyId) return
    attempt = { candidate: rlzyId, verifyCandidate: true }
    refresh()
  }

  function retry() {
    if (attempt.verifyCandidate && !profile.value) {
      attempt = initialAttempt(parseEntry(window.location.search))
    }
    refresh()
  }

  onMounted(refresh)
  onUnmounted(clearSession)

  return { embedded: entry.embedded, profile, choices, status, streamStatus, pendingApprovals, switcherVisible,
    retry, selectIdentity }
}
