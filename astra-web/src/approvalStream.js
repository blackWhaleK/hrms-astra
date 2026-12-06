const CLOSED = 2
const FIRST_RETRY_MS = 750
const MAX_RETRY_MS = 12_000

/** 一个身份对应一个订阅，清理时同时取消等待中的手动重连。 */
export function subscribeToApprovals(rlzyId, { onCount, onStatus }, {
  open = url => new EventSource(url),
  schedule = setTimeout,
  cancel = clearTimeout,
} = {}) {
  const url = '/api/v1/me/stream?' + new URLSearchParams({ rlzy_id: rlzyId })
  let connection
  let retryTimer
  let retryDelay = FIRST_RETRY_MS
  let disposed = false

  function retry() {
    onStatus('reconnecting')
    connection?.close()
    connection = undefined
    retryTimer = schedule(() => {
      retryTimer = undefined
      connect()
    }, retryDelay)
    retryDelay = Math.min(retryDelay * 2, MAX_RETRY_MS)
  }

  function connect() {
    if (disposed) return
    let source
    try {
      source = open(url)
    } catch {
      retry()
      return
    }
    connection = source
    const current = () => !disposed && connection === source
    source.addEventListener('open', () => {
      if (!current()) return
      retryDelay = FIRST_RETRY_MS
      onStatus('connected')
    })
    source.addEventListener('pending_approvals', event => {
      if (!current()) return
      let data
      try {
        data = JSON.parse(event.data)
      } catch {
        return
      }
      const count = data?.pendingApprovals
      if (Number.isSafeInteger(count) && count >= 0) onCount(count)
    })
    source.addEventListener('reconnect', () => {
      if (current()) retry()
    })
    source.addEventListener('error', () => {
      if (!current()) return
      // CONNECTING 交给浏览器重连，只有浏览器已关闭连接时才创建新订阅。
      if (source.readyState === CLOSED) {
        retry()
      } else {
        onStatus('reconnecting')
      }
    })
  }

  connect()
  return () => {
    disposed = true
    connection?.close()
    connection = undefined
    if (retryTimer !== undefined) cancel(retryTimer)
  }
}
