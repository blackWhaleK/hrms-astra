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
