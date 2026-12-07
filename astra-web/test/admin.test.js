import test from 'node:test'
import assert from 'node:assert/strict'
import { adminError, adminHref, adminSection, catalogDiff, catalogPath, draftEditor, editorDraft } from '../src/admin.js'
import { createApi } from '../src/api.js'
import { availableViews, resolveView } from '../src/portal.js'

test('only the standalone administrator can resolve admin deep links', () => {
  const route = adminHref('approval')
  assert.equal(adminSection(route), 'approval')
  assert.equal(adminSection('#/admin?section=unknown'), 'agents')
  assert.equal(resolveView(route, availableViews(false, ['ADMIN'])).key, 'admin')
  assert.equal(resolveView(route, availableViews(false, ['EMPLOYEE'])).key, 'chat')
  assert.equal(resolveView(route, availableViews(true, ['ADMIN'])).key, 'chat')
})

test('HTTP tool actions and history share the declarative tool resource', () => {
  assert.equal(catalogPath('tools'), '/admin/declarative-tools')
  assert.equal(catalogPath('tools', 'ext_hr_check', 'diff'), '/admin/declarative-tools/ext_hr_check/diff')
  assert.equal(catalogPath('skills', 'leave', 'rollback'), '/admin/skills/leave/rollback')
})

test('HTTP draft editing preserves schema and masks while rejecting duplicate query fields', () => {
  const editor = draftEditor('tools')
  editor.http.method = 'POST'
  editor.bodyText = '{"employee":"{{actor.rlzyId}}"}'
  editor.maskRows.push({ key: 'contact.phone', value: 'PHONE' })
  editor.queryRows.push({ key: 'status', value: 'open' })
  const post = editorDraft('tools', editor)
  assert.deepEqual(post.http.bodyTemplate, { employee: '{{actor.rlzyId}}' })
  assert.deepEqual(post.http.maskFields, { 'contact.phone': 'PHONE' })
  assert.deepEqual(post.http.queryMap, { status: 'open' })
  editor.http.method = 'GET'
  assert.equal(editorDraft('tools', editor).http.bodyTemplate, null)
  editor.queryRows.push({ key: 'status', value: 'duplicate' })
  assert.throws(() => editorDraft('tools', editor), SyntaxError)
})

test('catalog comparison preserves prompt sources and marks tool and skill changes', () => {
  const agent = (text, tools) => ({
    preview: { promptSections: [{ name: 'agent.persona', source: 'agent', revision: '1', text }], toolSnapshots: tools },
    boundSkills: [], model: {},
  })
  const [prompt, tools] = catalogDiff('agents', agent('原正文', []), agent('新版正文', [{ name: 'hr_lookup' }]))
  assert.equal(prompt.source, 'agent')
  assert.equal(prompt.status, 'changed')
  assert.ok(tools.rows.some(row => row.type === 'add' && row.text.includes('hr_lookup')))
  const [skill] = catalogDiff('skills', { markdownBody: '第一版' }, { markdownBody: '第二版' })
  assert.deepEqual(skill.rows.map(row => row.type), ['remove', 'add'])
})

test('admin API accepts 204 and displays the actual approval coverage gaps', async () => {
  const empty = createApi('RL000001', async () => new Response(null, { status: 204 }))
  assert.equal(await empty('/admin/approval-rules/rule', { method: 'DELETE' }), null)
  const conflict = createApi('RL000001', async () => Response.json({
    code: 'E_RELATION', detail: { missingApprovalCoverage: [{ toolName: 'ext_hr_apply', agentId: 'hr-demo' }] },
  }, { status: 409 }))
  await assert.rejects(() => conflict('/admin/agents/hr-demo/publish', { method: 'POST' }), error => {
    assert.equal(adminError(error), '缺少审批兜底：ext_hr_apply / hr-demo')
    return true
  })
})
