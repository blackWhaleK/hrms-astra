import assert from 'node:assert/strict'
import { test } from 'node:test'
import { approvalAnswer, approvalError } from '../src/approvalActions.js'

test('an approval answer sends the observed revision and optional trimmed opinion', () => {
  const item = { revision: 4, sessionKey: 'private-session' }
  assert.deepEqual(approvalAnswer(item, true, ' 已核验 '), { approve: true, expectedRevision: 4, reason: '已核验' })
  assert.deepEqual(approvalAnswer(item, false, ' '), { approve: false, expectedRevision: 4, reason: null })
})

test('approval conflicts and permission changes have distinct guidance', () => {
  assert.match(approvalError({ status: 409, code: 'E_VERIFICATION_REQUIRED' }), /状态已变化或已过期/)
  assert.match(approvalError({ status: 403, code: 'E_FORBIDDEN' }), /禁止自批或审批资格已变更/)
  assert.match(approvalError({ status: 409, code: 'E_LEDGER_INTEGRITY' }), /提交失败/)
})
