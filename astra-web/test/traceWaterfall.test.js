import assert from 'node:assert/strict'
import { test } from 'node:test'
import { createApi } from '../src/api.js'
import { availableViews, resolveView } from '../src/portal.js'
import { traceHref, traceSelection } from '../src/sessionRoutes.js'
import { traceFault, verifiedTrace } from '../src/traceIntegrity.js'
import { elapsed, spanStyle } from '../src/traceTiming.js'
import { requestMessages, traceWaterfall } from '../src/traceWaterfall.js'

function row(type, seq, time, { request, message, sources, ...context } = {}) {
  return {
    event: { type, seq, at: new Date(time).toISOString(), sourceEventSeqs: sources },
    context: { turn: 1, step: 1, agentRevision: 3, ...context },
    request, message,
  }
}

test('groups resumed steps and separates inference, approval, execution and active durations', () => {
  const tool = { toolUseId: 'call-1', toolName: 'hr_leave_apply' }
  const approval = { ...tool, decisionId: 'one' }
  const request = { usage: { settledSeq: 5 } }
  const trace = {
    integrityStatus: 'VERIFIED',
    entries: [
      row('turn/start', 1, 0), row('step/start', 2, 10),
      row('request/header', 3, 20, { request }), row('request/sent', 4, 25),
      row('cost/ledger', 5, 65, { sources: [3] }), row('assistant/message', 6, 75),
      row('tool/call', 7, 80, tool),
      row('decision/state', 8, 90, { ...approval, decisionStatus: 'PENDING' }),
      row('step/end', 9, 100, { endReason: 'parked' }),
      row('turn/end', 10, 105, { endReason: 'parked' }),
      row('decision/state', 11, 1100, { ...approval, decisionStatus: 'APPROVED' }),
      row('turn/start', 12, 1200, { trigger: 'approval-resume' }),
      row('step/start', 13, 1210),
      row('effect/intent', 14, 1230, tool), row('effect/settled', 15, 1280, tool),
      row('tool/result', 16, 1290, tool),
      row('step/end', 17, 1300, { endReason: 'completed' }),
      row('turn/end', 18, 1305, { endReason: 'completed' }),
    ],
  }
  const { turns: [turn], requests, axis } = traceWaterfall(trace)
  assert.equal(turn.steps.length, 1)
  assert.equal(turn.pausedMs, 1095)
  assert.equal(turn.run.elapsed, 210)
  assert.equal(turn.steps[0].run.elapsed, 180)
  assert.equal(turn.steps[0].endReason, 'completed')
  const [inference, execution, waiting] = turn.steps[0].nodes
  assert.equal(requests[0], inference)
  assert.equal(inference.duration, 40)
  assert.equal(execution.duration, 50)
  assert.equal(waiting.duration, 1010)
  assert.equal(waiting.status, 'APPROVED')
  assert.deepEqual(axis, { start: 0, end: 1305 })
})

test('uses the request sent boundary and legacy response without leaking a later attempt', () => {
  const trace = { integrityStatus: 'VERIFIED', entries: [
    row('request/header', 1, 0, { request: {} }),
    row('request/sent', 2, 10),
    row('request/header', 3, 40, { request: {} }),
    row('request/sent', 4, 55),
    row('assistant/message', 5, 80),
    row('step/end', 6, 85),
    row('request/header', 7, 90, { request: {}, step: 2 }),
    row('request/sent', 8, 100, { step: 2 }),
  ] }
  assert.deepEqual(traceWaterfall(trace).requests.map(node => node.duration), [null, 25, null])
  assert.equal(elapsed(80, 70), null)
  assert.deepEqual(spanStyle(25, 65, { start: 0, end: 100 }), { left: '25%', width: '40%' })
})

test('only earlier messages within the selected request compaction boundary are included', () => {
  const message = { role: 'USER', text: '脱敏内容', tools: [] }
  const trace = { integrityStatus: 'VERIFIED', entries: [
    row('user/message', 1, 0, { message }),
    row('compaction/summary', 3, 30, { message }),
    row('request/header', 4, 40, { request: { messages: { fromSeq: 3 } } }),
    row('assistant/message', 5, 50, { message }),
  ] }
  const { requests, messages } = traceWaterfall(trace)
  assert.deepEqual(requestMessages(messages, requests[0]).map(item => item.seq), [3])
})

test('locks failed projections and exposes only a numeric fault sequence from authorized 409 responses', async () => {
  const bad = { integrityStatus: 'FAILED', faultSeq: 7, entries: [row('request/header', 1, 0, { request: {} })] }
  assert.deepEqual(traceFault(bad), { faultSeq: 7 })
  assert.equal(verifiedTrace(bad, 'session-1'), null)
  assert.deepEqual(traceWaterfall(bad).requests, [])
  assert.deepEqual(traceFault({ integrityStatus: 'FAILED', faultSeq: 'payload' }), { faultSeq: null })
  assert.equal(traceFault({ status: 403, code: 'E_FORBIDDEN' }), null)
  const api = createApi('RL000009', async () => ({
    ok: false, status: 409, json: async () => ({
      code: 'E_LEDGER_INTEGRITY', detail: { faultSeq: 9, payload: 'private' },
    }),
  }))
  await assert.rejects(api('/sessions/session-1/trace'), error => {
    assert.deepEqual(traceFault(error), { faultSeq: 9 })
    assert.equal(error.detail, undefined)
    return true
  })
})

test('trace history deep links only resolve in the standalone workbench', () => {
  const hash = traceHref('session-1')
  assert.equal(traceSelection(hash), 'session-1')
  assert.equal(traceSelection('#/trace?session=../escape'), '')
  assert.equal(resolveView(hash, availableViews(false, ['EMPLOYEE'])).key, 'trace')
  assert.equal(resolveView(hash, availableViews(true, ['ADMIN'])).key, 'chat')
})
