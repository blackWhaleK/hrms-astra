import test from 'node:test'
import assert from 'node:assert/strict'
import { adminError, adminHref, adminSection } from '../src/admin.js'
import { createApi } from '../src/api.js'
import { auditPath, exposureBlock, ownedChat, setExposure } from '../src/mcp.js'
import { availableViews, resolveView } from '../src/portal.js'

test('MCP uses the existing admin-only workspace', () => {
  const href = adminHref('mcp')
  assert.equal(adminSection(href), 'mcp')
  assert.equal(resolveView(href, availableViews(false, ['ADMIN'])).key, 'admin')
  assert.equal(resolveView(href, availableViews(false, ['MANAGER'])).key, 'chat')
})

test('missing coverage and disabled tools block activation but never block withdrawal', () => {
  assert.match(exposureBlock({ enabled: true, covered: false }), /兜底/)
  assert.match(exposureBlock({ enabled: false, covered: true }), /启用/)
  assert.equal(exposureBlock({ enabled: true, covered: true }), '')
  assert.equal(exposureBlock({ exposed: true, covered: false, enabled: false }), '')
})

test('exposure sends an explicit boolean and preserves server refusal details', async () => {
  const api = createApi('admin', async (path, options) => {
    assert.equal(path, '/api/v1/admin/mcp/tools/hr_leave/exposure')
    assert.equal(options.method, 'PUT')
    assert.equal(options.headers['X-Rlzy-Id'], 'admin')
    assert.deepEqual(JSON.parse(options.body), { enabled: true })
    const missingApprovalCoverage = [{ toolName: 'hr_leave', agentId: 'astra.mcp' }]
    return Response.json({ detail: { missingApprovalCoverage } }, { status: 409 })
  })
  await assert.rejects(setExposure(api, 'hr_leave', true), error => /hr_leave.*astra.mcp/.test(adminError(error)))
})

test('audit pagination binds exact filters and omits unused fields', () => {
  assert.equal(auditPath({ rlzyId: ' A+B ', toolName: ' hr_leave ', outcome: 'PARKED' }, 2),
    '/admin/mcp/audits?rlzy_id=A%2BB&toolName=hr_leave&outcome=PARKED&page=2&size=20')
  assert.equal(auditPath({ rlzyId: '', toolName: '', outcome: '' }, 1), '/admin/mcp/audits?page=1&size=20')
})

test('audit links only open the current owner’s approval in a conversation', () => {
  const row = { rlzy_id: 'A', sessionKey: 's1', decisionId: 'd1' }
  assert.equal(ownedChat(row, 'A'), '#/chat?session=s1&decision=d1')
  assert.equal(ownedChat(row, 'B'), '')
  assert.equal(ownedChat({ rlzy_id: 'A' }, 'A'), '')
})
