import assert from 'node:assert/strict'
import { test } from 'node:test'
import { nextTick, shallowRef } from 'vue'
import { useModelLockNotice, useModelProvider } from '../src/composables/useModelProvider.js'
import { changesTimeline } from '../src/conversation.js'
import { timelineRows } from '../src/timelineRows.js'

const modelProviders = [{ providerId: 'deepseek', label: 'DeepSeek' }, { providerId: 'intranet', label: '内网' }]
const profile = { rlzy_id: 'RL01', defaultModelProvider: 'deepseek', modelProviders }

test('shows the switcher only for multiple enabled providers', () => {
  const identity = shallowRef(null)
  const models = useModelProvider(identity)
  assert.equal(models.visible.value, false)
  assert.deepEqual(models.withProvider({ kind: 'PROMPT' }), { kind: 'PROMPT' })
  identity.value = { ...profile, modelProviders: [] }
  assert.equal(models.visible.value, false)
  identity.value = { ...profile, modelProviders: modelProviders.slice(0, 1) }
  assert.equal(models.visible.value, false)
  identity.value = profile
  assert.equal(models.visible.value, true)
})

test('pins prompts and follow-ups at submission without changing steering or pending retries', () => {
  const models = useModelProvider(shallowRef(profile))
  const first = models.withProvider({ kind: 'PROMPT', commandId: '1' })
  models.select('intranet')
  models.select('disabled')
  assert.deepEqual(first, { kind: 'PROMPT', commandId: '1', modelProvider: 'deepseek' })
  for (const kind of ['PROMPT', 'FOLLOW_UP']) {
    assert.deepEqual(models.withProvider({ kind }), { kind, modelProvider: 'intranet' })
  }
  assert.deepEqual(models.withProvider({ kind: 'STEER' }), { kind: 'STEER' })
})

test('resets selection to the new identity default and clears it on sign out', () => {
  const identity = shallowRef(profile)
  const models = useModelProvider(identity)
  models.select('intranet')
  identity.value = { ...profile, rlzy_id: 'RL02' }
  assert.equal(models.selected.value, 'deepseek')
  identity.value = null
  assert.equal(models.selected.value, null)
  identity.value = { ...profile, defaultModelProvider: 'intranet' }
  assert.equal(models.selected.value, 'intranet')
})

test('only changes during a running or parked turn show the lock notice', async () => {
  const models = useModelProvider(shallowRef(profile))
  const state = shallowRef('IDLE')
  const notice = useModelLockNotice(models.selected, state)
  models.select('intranet')
  await nextTick()
  assert.equal(notice.value, '')
  for (const active of ['RUNNING', 'PARKED']) {
    state.value = active
    models.select(models.selected.value === 'intranet' ? 'deepseek' : 'intranet')
    await nextTick()
    assert.equal(notice.value, '当前回合已锁定原模型，新选择将在下一回合生效')
    state.value = 'IDLE'
    assert.equal(notice.value, '')
  }
})

test('refreshes and retains model fallback and rejection notices in timeline order', () => {
  assert.ok(changesTimeline('turn/start'))
  assert.ok(changesTimeline('inbox'))
  const notice = { kind: 'modelNotice', position: { seq: 3 }, text: '已切换至默认档位' }
  const reply = { kind: 'message', position: { seq: 4 }, text: '完成' }
  assert.deepEqual(timelineRows({ entries: [reply, notice] }, new Map()), [notice, reply])
})
