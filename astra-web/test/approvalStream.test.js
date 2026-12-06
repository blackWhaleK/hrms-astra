import assert from 'node:assert/strict'
import { test } from 'node:test'
import { subscribeToApprovals } from '../src/approvalStream.js'

function fixture(rlzyId = 'RL000009') {
  const connections = []
  const pending = new Map()
  const counts = []
  const statuses = []
  const timers = {
    schedule(run, delay) {
      const timer = Symbol()
      pending.set(timer, { run, delay })
      return timer
    },
    cancel(timer) { pending.delete(timer) },
  }
  function open(url) {
    const listeners = new Map()
    const connection = {
      url,
      readyState: 0,
      addEventListener(event, listener) { listeners.set(event, listener) },
      close() { this.readyState = 2 },
      emit(event, data) { listeners.get(event)?.({ data }) },
    }
    connections.push(connection)
    return connection
  }
  const dispose = subscribeToApprovals(rlzyId, {
    onCount: count => counts.push(count),
    onStatus: status => statuses.push(status),
  }, { open, ...timers })
  return { connections, pending, counts, statuses, dispose }
}

test('approval events update only from the current subscription and use a query identity', () => {
  const { connections, counts, dispose } = fixture('RL 9')
  const [source] = connections
  assert.equal(source.url, '/api/v1/me/stream?rlzy_id=RL+9')
  for (const payload of ['malformed', '{}', '{"pendingApprovals":-1}', '{"pendingApprovals":1.5}']) {
    source.emit('pending_approvals', payload)
  }
  source.emit('pending_approvals', '{"pendingApprovals":4}')
  dispose()
  assert.equal(source.readyState, 2)
  source.emit('pending_approvals', '{"pendingApprovals":99}')
  assert.deepEqual(counts, [4])
})

test('browser-manageable errors do not create competing connections', () => {
  const { connections, pending, statuses, dispose } = fixture()
  const [source] = connections
  source.emit('open')
  source.emit('error')
  source.emit('open')
  assert.equal(connections.length, 1)
  assert.equal(pending.size, 0)
  assert.deepEqual(statuses, ['connected', 'reconnecting', 'connected'])
  dispose()
})

test('shutdown reconnect replaces the old source once and teardown cancels a scheduled retry', () => {
  const { connections, pending, counts, dispose } = fixture()
  const [original] = connections
  original.emit('reconnect', '{"reason":"shutdown"}')
  original.emit('reconnect', '{"reason":"shutdown"}')
  assert.equal(original.readyState, 2)
  assert.equal(pending.size, 1)
  const [[timer, { run }]] = pending
  pending.delete(timer)
  run()
  assert.equal(connections.length, 2)
  original.emit('pending_approvals', '{"pendingApprovals":99}')
  const current = connections[1]
  current.emit('pending_approvals', '{"pendingApprovals":2}')
  assert.deepEqual(counts, [2])
  current.readyState = 2
  current.emit('error')
  const [{ run: staleRetry }] = pending.values()
  dispose()
  assert.equal(pending.size, 0)
  staleRetry()
  assert.equal(connections.length, 2)
})
