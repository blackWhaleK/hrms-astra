const CHAT_HASH = '#/chat'

export function chatSelection(hash) {
  if (!hash.startsWith(CHAT_HASH + '?')) return {}
  const query = new URLSearchParams(hash.slice(CHAT_HASH.length + 1))
  const sessionKey = recordKey(query.get('session'))
  if (!sessionKey) return {}
  return { sessionKey, decisionId: recordKey(query.get('decision')) }
}

function recordKey(value) {
  return /^[A-Za-z0-9_-]{1,64}$/.test(value ?? '') ? value : ''
}

export function chatHref({ sessionKey, decisionId } = {}) {
  if (!sessionKey) return CHAT_HASH
  const query = new URLSearchParams({ session: sessionKey })
  if (decisionId) query.set('decision', decisionId)
  return CHAT_HASH + '?' + query
}

const TRACE_HASH = '#/trace'

export function traceSelection(hash) {
  if (!hash.startsWith(TRACE_HASH + '?')) return ''
  return recordKey(new URLSearchParams(hash.slice(TRACE_HASH.length + 1)).get('session'))
}

export function traceHref(sessionKey) {
  return sessionKey ? TRACE_HASH + '?' + new URLSearchParams({ session: sessionKey }) : TRACE_HASH
}
