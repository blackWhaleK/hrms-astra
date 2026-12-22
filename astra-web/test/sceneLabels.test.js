import assert from 'node:assert/strict'
import test from 'node:test'
import { h } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { createServer } from 'vite'
import { ADMIN_SECTIONS, catalogPath } from '../src/admin.js'

test('scene navigation keeps the agents resource', () => {
  assert.equal(new Map(ADMIN_SECTIONS).get('agents'), '场景编排')
  assert.equal(catalogPath('agents', 'recruit-talent'), '/admin/agents/recruit-talent')
})

test('chat and trace distinguish scene versions from the assistant speaker', async t => {
  const vite = await createServer({ server: { middlewareMode: true, hmr: false, watch: null } })
  t.after(() => vite.close())
  async function render(name, props) {
    const component = await vite.ssrLoadModule('/src/components/' + name + '.vue')
    return renderToString(h(component.default, props))
  }

  const timeline = {
    entries: [{ kind: 'message', role: 'ASSISTANT', text: '回复', position: { seq: 2 } }],
    revisionChanges: [{ position: { seq: 1 }, fromRevision: 2, toRevision: 3 }],
  }
  const chat = await render('ChatTimeline', { timeline, previews: new Map(), rlzyId: 'A' })
  assert.match(chat, /已自动切换至场景配置 v3/)
  assert.match(chat, /<h3>助手<\/h3>/)

  const request = { agentId: 'recruit-talent', agentRevision: 3, promptSections: [] }
  const node = { seq: 1, turn: 1, step: 1, request }
  const trace = await render('TraceInspector', { node, requests: [node], messages: [] })
  assert.match(trace, /场景 v3/)
  assert.match(trace, /recruit-talent/)
})
