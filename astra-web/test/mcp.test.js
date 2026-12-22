import test from 'node:test'
import assert from 'node:assert/strict'
import { adminError, adminHref, adminSection } from '../src/admin.js'
import { createApi } from '../src/api.js'
import { auditPath, exposureBlock, exposureIssue, matchesScene, MCP_SCENES, ownedChat, setExposure } from '../src/mcp.js'
import { availableViews, resolveView } from '../src/portal.js'

test('MCP uses the existing admin-only workspace', () => {
  const href = adminHref('mcp')
  assert.equal(adminSection(href), 'mcp')
  assert.equal(resolveView(href, availableViews(false, ['ADMIN'])).key, 'admin')
  assert.equal(resolveView(href, availableViews(false, ['MANAGER'])).key, 'chat')
})

const scene = {
  name: '招聘管理场景', agentId: 'recruit-talent', endpointPath: '/hr/mcp/recruit-talent',
  activeRevision: 2, enabled: true, covered: true, exposed: false,
  tools: [{ toolName: 'recruit_recent_resumes' }],
}

test('scene search includes names, identifiers and bound tools', () => {
  for (const term of ['', ' 招聘 ', 'TALENT', 'Recent_Resumes']) assert.ok(matchesScene(scene, term))
  assert.equal(matchesScene(scene, 'hr_payslip'), false)
})

test('unpublished, disabled and uncovered scenes block activation but allow withdrawal', () => {
  assert.equal(exposureBlock(scene), '')
  for (const [change, reason] of [
    [{ activeRevision: 0 }, /发布/], [{ activeRevision: -1 }, /发布/],
    [{ enabled: false }, /停用/], [{ covered: false }, /兜底/],
  ]) {
    const blocked = { ...scene, ...change }
    assert.match(exposureBlock(blocked), reason)
    const exposed = { ...blocked, exposed: true }
    assert.equal(exposureBlock(exposed), '')
    assert.match(exposureIssue(exposed), reason)
  }
})

test('GET loads scene endpoints and PUT withdraws exposure with an explicit false', async () => {
  const api = createApi('admin', async (path, options) => {
    if (options.method === 'GET') {
      assert.equal(path, '/api/v1/admin/mcp/scenes')
      return Response.json([{ ...scene, exposed: true }])
    }
    assert.equal(path, '/api/v1/admin/mcp/scenes/recruit-talent/exposure')
    assert.equal(options.method, 'PUT')
    assert.deepEqual(JSON.parse(options.body), { enabled: false })
    return Response.json(scene)
  })
  const [current] = await api(MCP_SCENES)
  assert.equal(current.endpointPath, scene.endpointPath)
  assert.deepEqual(await setExposure(api, current.agentId, false), scene)
})

test('exposure sends an explicit boolean and preserves server refusal details', async () => {
  const api = createApi('admin', async (path, options) => {
    assert.equal(path, '/api/v1/admin/mcp/scenes/hr-self-service/exposure')
    assert.equal(options.method, 'PUT')
    assert.equal(options.headers['X-Rlzy-Id'], 'admin')
    assert.deepEqual(JSON.parse(options.body), { enabled: true })
    const missingApprovalCoverage = [{ toolName: 'hr_leave', agentId: 'hr-self-service' }]
    return Response.json({ detail: { missingApprovalCoverage } }, { status: 409 })
  })
  await assert.rejects(setExposure(api, 'hr-self-service', true), error => /hr_leave.*hr-self-service/.test(adminError(error)))
})

test('audit pagination binds exact filters and omits unused fields', () => {
  assert.equal(auditPath({ agentId: ' hr-self-service ', rlzyId: ' A+B ', toolName: ' hr_leave ', outcome: 'PARKED' }, 2),
    '/admin/mcp/audits?agentId=hr-self-service&rlzy_id=A%2BB&toolName=hr_leave&outcome=PARKED&page=2&size=20')
  assert.equal(auditPath({ agentId: ' ', rlzyId: '', toolName: '', outcome: '' }, 1), '/admin/mcp/audits?page=1&size=20')
})

test('audit links only open the current owner’s approval in a conversation', () => {
  const row = { rlzy_id: 'A', sessionKey: 's1', decisionId: 'd1' }
  assert.equal(ownedChat(row, 'A'), '#/chat?session=s1&decision=d1')
  assert.equal(ownedChat(row, 'B'), '')
  assert.equal(ownedChat({ rlzy_id: 'A' }, 'A'), '')
})
