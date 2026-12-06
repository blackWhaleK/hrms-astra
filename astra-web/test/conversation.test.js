import assert from 'node:assert/strict'
import { test } from 'node:test'
import { ApiError, createApi } from '../src/api.js'
import { chatHref, chatSelection } from '../src/sessionRoutes.js'
import { appendDelta, messageKinds, pendingPreviews } from '../src/conversation.js'
import { subscribeToSession } from '../src/sessionStream.js'

function fixture(after) {
  const connections = []
  const timers = new Map()
  const ledger = []
  const deltas = []
  const stream = subscribeToSession({
    path: '/sessions/chat-1', sessionKey: 'chat-1', rlzyId: 'RL 9', after,
  }, { onStatus() {}, onLedger: event => ledger.push(event.seq), onDelta: frame => deltas.push(frame) }, {
    open(url) {
      const listeners = new Map()
      const source = {
        url, closed: false,
        addEventListener(name, callback) { listeners.set(name, callback) },
        close() { this.closed = true },
        emit(name, body, lastEventId) {
          listeners.get(name)?.({ data: JSON.stringify(body), lastEventId: String(lastEventId ?? '') })
        },
        ledger(seq) { this.emit('ledger', { seq, sessionKey: 'chat-1' }, seq) },
      }
      connections.push(source)
      return source
    },
    schedule(callback) {
      const id = Symbol()
      timers.set(id, callback)
      return id
    },
    cancel(id) { timers.delete(id) },
  })
  return {
    connections, ledger, deltas, stream, timers,
    retry() {
      const [[id, run]] = timers
      timers.delete(id)
      run()
      return connections.at(-1)
    },
  }
}

test('reconnects from committed ledger IDs and discards duplicate or stale events', () => {
  const client = fixture(3)
  const [original] = client.connections
  assert.equal(original.url, '/api/v1/sessions/chat-1/stream?after=3&rlzy_id=RL+9')
  original.ledger(3)
  original.ledger(4)
  original.emit('text_delta', { assistantSeq: 6, offset: 0, text: '正文' })
  original.emit('reconnect', { reason: 'shutdown' })
  original.ledger(5)
  assert.equal(original.closed, true)
  const replacement = client.retry()
  assert.match(replacement.url, /after=4&/)
  replacement.ledger(4)
  replacement.ledger(5)
  assert.deepEqual(client.ledger, [4, 5])
  assert.deepEqual(client.deltas, [{ assistantSeq: 6, offset: 0, text: '正文' }])
  client.stream.dispose()
  assert.equal(replacement.closed, true)
})

test('gaps restart from the applied snapshot and teardown cancels a pending network retry', () => {
  const client = fixture(3)
  client.stream.advanceToSnapshot(5)
  client.connections[0].ledger(7)
  const replacement = client.retry()
  assert.match(replacement.url, /after=5&/)
  replacement.ledger(6)
  replacement.ledger(7)
  replacement.emit('error')
  const [delayedRetry] = client.timers.values()
  client.stream.dispose()
  delayedRetry()
  assert.equal(client.connections.length, 2)
  assert.equal(client.timers.size, 0)
  assert.deepEqual(client.ledger, [6, 7])
})

test('transient frames use UTF-16 offsets and yield to a committed snapshot', () => {
  const frame = (assistantSeq, offset, text) => ({ assistantSeq, offset, text })
  const first = appendDelta(new Map(), 8, frame(9, 0, '🧾'))
  assert.equal(appendDelta(first, 8, frame(9, 0, '🧾')), first)
  assert.equal(appendDelta(first, 8, frame(9, 3, '跳过缺口')), first)
  const next = appendDelta(first, 8, frame(9, 2, '正文'))
  assert.equal(next.get(9), '🧾正文')
  assert.equal(appendDelta(next, 9, frame(9, 4, '迟到')), next)
  assert.deepEqual([...pendingPreviews(next, 9)], [])
})

test('message kinds respect the active turn boundary', () => {
  assert.deepEqual(messageKinds('IDLE'), ['PROMPT'])
  assert.deepEqual(messageKinds('RUNNING'), ['STEER', 'FOLLOW_UP'])
  assert.deepEqual(messageKinds('PARKED'), ['FOLLOW_UP'])
})

test('chat links only encode a session and an optional decision focus', () => {
  const target = { sessionKey: 'session-1', decisionId: 'decision-2' }
  assert.deepEqual(chatSelection(chatHref(target)), target)
  assert.deepEqual(chatSelection('#/chat?decision=decision-2'), {})
  assert.deepEqual(chatSelection('#/chat?session=%00'), {})
  assert.equal(chatHref({ ...target, text: 'private' }), '#/chat?session=session-1&decision=decision-2')
})

test('identity-scoped API sends a JSON command and exposes only stable error metadata', async () => {
  const command = { text: '问题', kind: 'PROMPT', clientId: 'client', commandId: 'command' }
  const controller = new AbortController()
  const api = createApi('RL000009', async (url, options) => {
    assert.equal(url, '/api/v1/sessions/chat-1/messages')
    assert.equal(options.headers['X-Rlzy-Id'], 'RL000009')
    assert.equal(options.cache, 'no-store')
    assert.equal(options.signal, controller.signal)
    assert.deepEqual(JSON.parse(options.body), command)
    return { ok: false, status: 409, json: async () => ({ code: 'E_VERIFICATION_REQUIRED', detail: 'private' }) }
  })
  await assert.rejects(api('/sessions/chat-1/messages', { method: 'POST', body: command, signal: controller.signal }),
    error => error instanceof ApiError && error.status === 409 && error.code === 'E_VERIFICATION_REQUIRED' &&
      !error.message.includes('private'))
})
