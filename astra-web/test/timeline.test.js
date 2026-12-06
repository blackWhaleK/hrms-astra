import assert from 'node:assert/strict'
import { test } from 'node:test'
import { approvalLabel } from '../src/approvalStatus.js'
import { secureDetailAccess } from '../src/secureDetails.js'
import { timelineRows } from '../src/timelineRows.js'

test('tool results update their own calling card and keep approval and L4 positions', () => {
  const timeline = {
    headSeq: 10,
    revisionChanges: [{ position: { seq: 1 }, fromRevision: 3, toRevision: 2 }],
    entries: [
      { kind: 'message', position: { seq: 2 }, text: '' },
      { kind: 'toolProgress', position: { seq: 3 }, toolUseId: 't', status: 'STARTED' },
      { kind: 'approval', position: { seq: 4 }, status: 'CONSUMED' },
      { kind: 'toolProgress', position: { seq: 5 }, toolUseId: 't', status: 'COMPLETED' },
      { kind: 'secureCard', position: { seq: 5 } },
      { kind: 'toolProgress', position: { seq: 7 }, toolUseId: 't', status: 'STARTED' },
      { kind: 'message', position: { seq: 9 }, text: '<img src=x onerror=alert(1)>' },
    ],
  }
  const rows = timelineRows(timeline, new Map([[9, '重复正文'], [11, '下一条正文']]))
  assert.deepEqual(rows.map(row => [row.kind, row.position.seq]), [
    ['revisionChange', 1], ['toolProgress', 3], ['approval', 4], ['secureCard', 5],
    ['toolProgress', 7], ['message', 9], ['message', 11],
  ])
  assert.equal(rows[1].status, 'COMPLETED')
  assert.equal(rows[4].status, 'STARTED')
  assert.equal(approvalLabel(rows[2].status), '已通过')
  assert.equal(rows[5].text, '<img src=x onerror=alert(1)>')
})

test('secure details fetch only on unlock and clearing rejects a late response', async () => {
  const reads = []
  let state = { status: 'locked', details: null }
  const access = secureDetailAccess(signal => new Promise(resolve => reads.push({ signal, resolve })),
    value => { state = value })
  assert.equal(reads.length, 0)
  const first = access.unlock()
  const duplicate = access.unlock()
  await duplicate
  assert.equal(reads.length, 1)
  assert.equal(state.status, 'loading')
  access.clear()
  assert.equal(reads[0].signal.aborted, true)
  const second = access.unlock()
  reads[0].resolve({ net_pay: 100 })
  await first
  assert.deepEqual(state, { status: 'loading', details: null })
  reads[1].resolve({ net_pay: 200 })
  await second
  assert.deepEqual(state, { status: 'open', details: { net_pay: 200 } })
  access.clear()
  assert.deepEqual(state, { status: 'locked', details: null })
})

test('an unauthorized secure details request retains no details', async () => {
  let state
  const access = secureDetailAccess(() => { throw { status: 403 } }, value => { state = value })
  await access.unlock()
  assert.deepEqual(state, { status: 'forbidden', details: null })
})
