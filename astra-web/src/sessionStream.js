const FIRST_RETRY_MS = 750
const MAX_RETRY_MS = 12_000

function readJson(event) {
  try {
    return JSON.parse(event.data)
  } catch {
    return null
  }
}

export function subscribeToSession({ path, sessionKey, rlzyId, after }, { onStatus, onLedger, onDelta }, {
  open = url => new EventSource(url),
  schedule = setTimeout,
  cancel = clearTimeout,
} = {}) {
  let cursor = after
  let connection
  let timer
  let disposed = false
  let delay = FIRST_RETRY_MS

  function reconnect() {
    connection?.close()
    connection = undefined
    onStatus('reconnecting')
    timer = schedule(() => {
      timer = undefined
      connect()
    }, delay)
    delay = Math.min(delay * 2, MAX_RETRY_MS)
  }

  function connect() {
    if (disposed) return
    let source
    const query = new URLSearchParams({ after: cursor, rlzy_id: rlzyId })
    try {
      source = open('/api/v1' + path + '/stream?' + query)
    } catch {
      reconnect()
      return
    }
    connection = source
    const current = () => !disposed && connection === source
    const retry = () => { if (current()) reconnect() }
    source.addEventListener('error', retry)
    source.addEventListener('reconnect', retry)
    source.addEventListener('open', () => {
      if (!current()) return
      delay = FIRST_RETRY_MS
      onStatus('connected')
    })
    source.addEventListener('ledger', event => {
      if (!current()) return
      const seq = Number(event.lastEventId)
      if (!Number.isSafeInteger(seq) || seq <= cursor) return
      const data = readJson(event)
      if (seq !== cursor + 1 || data?.seq !== seq || data.sessionKey !== sessionKey) {
        // 浏览器已接收 event ID，发布层只接受连续账本，缺口时用自己的游标重建 EventSource。
        reconnect()
        return
      }
      cursor = seq
      onLedger(data)
    })
    source.addEventListener('text_delta', event => {
      if (!current()) return
      const data = readJson(event)
      if (Number.isSafeInteger(data?.assistantSeq) && data.assistantSeq > 0 &&
          Number.isSafeInteger(data.offset) && data.offset >= 0 && typeof data.text === 'string' && data.text) {
        onDelta(data)
      }
    })
  }

  connect()

  return {
    advanceToSnapshot(seq) { cursor = Math.max(cursor, seq) },
    dispose() {
      disposed = true
      connection?.close()
      if (timer !== undefined) cancel(timer)
    },
  }
}
