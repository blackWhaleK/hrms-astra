import assert from 'node:assert/strict'
import { test } from 'node:test'
import {
  availableViews, initialIdentity, isDevelopmentPortal, parseEntry, resolveView, showDevelopmentSwitcher,
} from '../src/portal.js'
import { loadPortalSession } from '../src/portalSession.js'

const PROFILE = { rlzy_id: 'RL000009', roles: ['EMPLOYEE'] }
const IDENTITIES = [{ rlzy_id: 'RL000009', name: '模拟员工' }]
const ME = '/api/v1/me'
const BOOTSTRAP = ME + '/dev-identities'

function stub(responses) {
  const calls = []
  const request = async (url, options) => {
    calls.push({ url, options })
    const [status, body] = responses.shift()
    return { status, ok: status >= 200 && status < 300, json: async () => body }
  }
  return { calls, request }
}

test('embedded identity is pinned to the URL and never reads remembered identities', () => {
  const fromStorage = () => { assert.fail('embedded entry must not read remembered identities') }
  const embedded = parseEntry('?rlzy_id=RL000007&embed=1')
  assert.deepEqual(embedded, { rlzy_id: 'RL000007', embedded: true })
  assert.equal(initialIdentity(embedded, fromStorage), 'RL000007')
  for (const search of ['?embed=1', '?embed=1&rlzy_id=', '?embed=1&rlzy_id=%0A']) {
    assert.equal(initialIdentity(parseEntry(search), fromStorage), '')
  }
})

test('standalone identity prefers a valid URL value, then the remembered value', () => {
  assert.equal(initialIdentity(parseEntry('?rlzy_id=RL000007&embed=0'), () => 'RL000009'), 'RL000007')
  assert.equal(initialIdentity(parseEntry(''), () => 'RL000009'), 'RL000009')
  assert.equal(initialIdentity(parseEntry(''), () => 'x'.repeat(65)), '')
  assert.equal(parseEntry('?embed=true').embedded, false)
})

test('navigation falls back to chat for empty, unknown and unauthorized hashes', () => {
  const employee = availableViews(false, ['EMPLOYEE'])
  for (const hash of ['', '#/unknown', '#/admin']) {
    assert.equal(resolveView(hash, employee).key, 'chat')
  }
  assert.equal(resolveView('#/approvals', employee).key, 'approvals')
  assert.equal(resolveView('#/admin', availableViews(false, ['ADMIN'])).key, 'admin')
  assert.equal(resolveView('#/admin', availableViews(true, ['ADMIN'])).key, 'chat')
  assert.equal(availableViews(true).length, 1)
})

test('only a standalone development portal with an enabled backend shows the switcher', () => {
  const enabled = { devSwitcher: { enabled: true } }
  assert.equal(showDevelopmentSwitcher(isDevelopmentPortal(false, true, 'dev.company'), enabled), true)
  assert.equal(showDevelopmentSwitcher(isDevelopmentPortal(false, false, 'localhost'), enabled), true)
  assert.equal(showDevelopmentSwitcher(isDevelopmentPortal(true, true, 'localhost'), enabled), false)
  assert.equal(showDevelopmentSwitcher(isDevelopmentPortal(false, false, 'hr.company'), enabled), false)
  assert.equal(showDevelopmentSwitcher(true, { devSwitcher: { enabled: false } }), false)
})

test('bare entry accepts proxy-supplied identity from /me before consulting bootstrap', async () => {
  const { request, calls } = stub([[200, PROFILE]])
  assert.deepEqual(await loadPortalSession({ development: true }, request), { kind: 'ready', profile: PROFILE })
  assert.deepEqual(calls.map(call => call.url), [ME])
  assert.equal(calls[0].options.headers, undefined)
})

test('bare entry uses anonymous bootstrap only after a 401 and only in development', async () => {
  const local = stub([[401], [200, IDENTITIES]])
  assert.deepEqual(await loadPortalSession({ development: true }, local.request), {
    kind: 'choose', identities: IDENTITIES,
  })
  assert.deepEqual(local.calls.map(call => call.url), [ME, BOOTSTRAP])
  assert.equal(local.calls[1].options.headers, undefined)

  const disabled = stub([[401], [404]])
  assert.deepEqual(await loadPortalSession({ development: true }, disabled.request), { kind: 'unauthorized' })

  for (const [status, development, kind] of [[401, false, 'unauthorized'], [503, true, 'unavailable']]) {
    const transport = stub([[status]])
    assert.deepEqual(await loadPortalSession({ development }, transport.request), { kind })
    assert.deepEqual(transport.calls.map(call => call.url), [ME])
  }
})

test('embedded bootstrap makes no request without a URL identity and rejects mismatches', async () => {
  const noRequest = stub([])
  assert.deepEqual(await loadPortalSession({ embedded: true, development: true }, noRequest.request),
    { kind: 'missing-embedded' })
  assert.equal(noRequest.calls.length, 0)

  const transport = stub([[200, PROFILE]])
  assert.deepEqual(await loadPortalSession({ embedded: true, candidate: 'RL000007' }, transport.request),
    { kind: 'identity-mismatch' })
  assert.deepEqual(transport.calls[0].options.headers, { 'X-Rlzy-Id': 'RL000007' })
  const unauthorized = stub([[401]])
  assert.deepEqual(await loadPortalSession({ embedded: true, candidate: 'RL000007', development: true },
    unauthorized.request), { kind: 'unauthorized' })
  assert.equal(unauthorized.calls.length, 1)
})

test('manual identity switching requires that /me actually resolves the selected identity', async () => {
  const mismatch = stub([[200, PROFILE]])
  assert.deepEqual(await loadPortalSession({ candidate: 'RL000007', verifyCandidate: true }, mismatch.request),
    { kind: 'identity-mismatch' })
  const disabled = stub([[200, PROFILE]])
  assert.deepEqual(await loadPortalSession({ candidate: 'RL000009', verifyCandidate: true }, disabled.request),
    { kind: 'unauthorized' })
  const profile = { ...PROFILE, devSwitcher: { enabled: true } }
  const selected = stub([[200, profile]])
  assert.deepEqual(await loadPortalSession({ candidate: 'RL000009', verifyCandidate: true }, selected.request),
    { kind: 'ready', profile })
})


test('a stale remembered development identity falls back to headerless profile discovery', async () => {
  const proxy = { ...PROFILE, rlzy_id: 'RL000007' }
  const transport = stub([[200, PROFILE], [200, proxy]])
  assert.deepEqual(await loadPortalSession({ candidate: 'RL000009', remembered: true, development: true },
    transport.request), { kind: 'ready', profile: proxy })
  assert.deepEqual(transport.calls.map(call => call.options.headers), [{ 'X-Rlzy-Id': 'RL000009' }, undefined])
})
