import assert from 'node:assert/strict'
import test from 'node:test'
import { createRenderer, h, nextTick, provide, ref } from 'vue'
import { build } from 'vite'

// 通过项目自己的 Vite 配置编译客户端组件，在 Vue 内存渲染器中触发原生控件事件。
const bundle = await build({
  logLevel: 'error',
  // 内存渲染器没有 Canvas，保留真实的选项校验与下载处理，仅替换绘图库边界。
  plugins: [{
    name: 'memory-chart', enforce: 'pre',
    load(id) {
      if (id.endsWith('/src/charts.js')) return 'export function drawChart(element) { return element }'
    },
  }],
  build: {
    lib: { entry: 'test-support/workspace.js', formats: ['es'], fileName: 'components' }, write: false, minify: false,
    rolldownOptions: { external: ['vue', 'marked'], output: { codeSplitting: false } },
  },
})
let code = bundle[0].output.find(chunk => chunk.isEntry).code
for (const name of ['vue', 'marked']) code = code.replaceAll('from "' + name + '"', 'from "' + import.meta.resolve(name) + '"')
const components = await import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'))

globalThis.Document = class {}
const rootDocument = new Document()

function node(type, text = '') {
  return {
    type, text, props: {}, children: [], options: [],
    addEventListener(event, callback) { this[event] = callback },
    getRootNode() { return rootDocument }, showModal() { this.open = true }, close() { this.open = false },
  }
}
function remove(child) {
  if (child.parent) child.parent.children.splice(child.parent.children.indexOf(child), 1)
}
const renderer = createRenderer({
  createElement: type => node(type), createText: text => node('text', text), createComment: () => node('comment'),
  remove, parentNode: child => child.parent,
  nextSibling: child => child.parent.children[child.parent.children.indexOf(child) + 1],
  insert(child, parent, anchor) {
    remove(child)
    child.parent = parent
    parent.children.splice(anchor ? parent.children.indexOf(anchor) : parent.children.length, 0, child)
  },
  setText(child, text) { child.text = text },
  setElementText(child, text) { child.text = text; child.children = [] },
  patchProp(child, key, old, value) { child.props[key] = value },
  setScopeId() {},
})
const collect = element => [element, ...element.children.flatMap(collect)]
const tick = async () => { await new Promise(resolve => setImmediate(resolve)); await nextTick() }
const submit = element => element.props.onSubmit({ preventDefault() {} })
function input(element, value) {
  element.value = value
  element.input({ target: element })
}

async function mount(t, name, props, request) {
  if (request) t.mock.method(globalThis, 'fetch', request)
  const profile = ref({ rlzy_id: 'A' })
  let workspace
  const root = node('root')
  const app = renderer.createApp({
    setup() {
      workspace = components.useWorkspaceFiles(profile)
      provide(components.workspaceKey, workspace)
      provide(components.modelProviderKey, components.useModelProvider(profile))
      return () => h(components[name], props)
    },
  })
  app.mount(root)
  t.after(() => app.unmount())
  await tick()
  const all = type => collect(root).filter(item => item.type === type)
  const content = () => collect(root).map(item => item.text || item.props.innerHTML).join(' ')
  const click = label => all('button').find(button => button.text.trim() === label).props.onClick()
  return { all, content, click, workspace, profile }
}

const question = {
  kind: 'questionCard', decisionId: 'q/1', position: { seq: 4 }, status: 'PENDING', revision: 2,
  questions: [
    { id: 'format', question: '格式', options: ['表格', '文档'] },
    { id: 'data', question: '范围', multiSelect: true, allowCustom: true, options: ['今年', '去年'] },
  ],
}

async function session(t, entries, runState = 'PARKED', onPost) {
  const posts = []
  const snapshot = { sessionKey: 's', entries, runState, headSeq: 5 }
  const view = await mount(t, 'ChatSession', {
    rlzyId: 'A', clientId: 'client', sessionKey: 's', agentNames: new Map(), embedded: true,
  }, async (path, options) => {
    if (options.method === 'POST') {
      posts.push([path, JSON.parse(options.body)])
      onPost?.()
    }
    return Response.json(path.endsWith('timeline') ? snapshot : { title: '测试' })
  })
  return { ...view, posts, snapshot }
}

test('pending card and composer share the owner answer route, never FOLLOW_UP', async t => {
  const { content, all, posts } = await session(t, [question])
  assert.match(content(), /等待你确认/)
  assert.doesNotMatch(content(), /排队下一问/)
  input(all('textarea')[0], ' 我的回答 ')
  await submit(all('form').at(-1))
  assert.deepEqual(posts, [['/api/v1/sessions/s/questions/q%2F1/answer',
    { action: 'ANSWER', expectedRevision: 2, freeText: '我的回答' }]])
})

test('card submits single, multiple and optional custom answers together', async t => {
  const { all, posts } = await session(t, [question])
  const options = all('input').filter(item => item.props.type !== 'file')
  for (const i of [0, 1, 2, 3, 4]) options[i].props.onChange({ target: { checked: true } })
  await tick()
  input(all('input').find(item => item.props.type === 'text'), '本月')
  await submit(all('form').at(0))
  assert.deepEqual(posts[0][1].answers, [
    { id: 'format', selected: ['文档'] }, { id: 'data', selected: ['今年', '去年'], customText: '本月' },
  ])
})

test('skip carries no answers', async t => {
  const { click, posts } = await session(t, [question])
  await click('跳过问题')
  assert.deepEqual(posts[0][1], { action: 'SKIP', expectedRevision: 2 })
})

test('stale parked snapshot is checked again before enqueue', async t => {
  const { content, all, posts, snapshot } = await session(t, [])
  assert.match(content(), /等待审批/)
  input(all('textarea')[0], '回答')
  snapshot.entries = [question]
  snapshot.headSeq++
  await submit(all('form').at(-1))
  assert.match(posts[0][0], /questions.*answer/)
})

test('retry after a lost acknowledgement cannot answer a newly discovered question', async t => {
  const { all, posts, snapshot, content } = await session(t, [], 'IDLE', () => { throw new Error('断开连接') })
  input(all('textarea')[0], '请生成报告')
  await submit(all('form').at(-1))
  assert.match(content(), /重试发送/)
  snapshot.runState = 'PARKED'
  snapshot.entries = [question]
  snapshot.headSeq++
  await submit(all('form').at(-1))
  await tick()
  assert.equal(posts.length, 1)
  assert.match(content(), /等待你确认/)
  assert.match(content(), /原消息未重发/)
})

test('composer removes uploaded chips and sends server paths only', async t => {
  const { all, posts } = await session(t, [], 'IDLE')
  const original = globalThis.XMLHttpRequest
  t.after(() => { globalThis.XMLHttpRequest = original })
  globalThis.XMLHttpRequest = class {
    upload = {}
    open(method, path) { assert.equal(path, '/api/v1/files') }
    setRequestHeader(key, value) { assert.deepEqual([key, value], ['X-Rlzy-Id', 'A']) }
    send(data) {
      const fileName = data.get('file').name
      this.upload.onprogress({ lengthComputable: true, loaded: 1, total: 2 })
      this.status = 201
      this.response = { path: 'uploads/' + fileName, fileName }
      this.onload()
      this.onloadend()
    }
  }
  const picker = all('input')[0]
  picker.files = ['a.md', 'b.md'].map(name => new File(['secret'], name))
  await picker.props.onChange()
  await tick()
  all('button').find(item => item.props['aria-label'] === '移除 a.md').props.onClick()
  input(all('textarea')[0], '分析')
  await submit(all('form').at(-1))
  assert.deepEqual(posts[0][1].attachments, ['uploads/b.md'])
  assert.doesNotMatch(JSON.stringify(posts), /secret/)
})

test('preview follows actual offsets, switches sheet and clears private data when identity changes', async t => {
  const requests = []
  const { workspace, profile, content, all } = await mount(t, 'WorkspaceDrawer', { rlzyId: 'A' }, async path => {
    requests.push(path)
    const query = new URL(path, 'http://localhost').searchParams
    const offset = +query.get('offset')
    return Response.json({ format: 'xlsx', sheets: ['甲', '乙'], sheet: query.get('sheet') || '甲',
      totalUnits: 30, range: { start: offset, end: offset + 2 }, nextOffset: offset + 3, hasMore: true, content: [['正文']] })
  })
  await workspace.preview('uploads/a&b.xlsx')
  assert.match(content(), /正文/)
  assert.match(requests[0], /a%26b/)
  await workspace.flip(true)
  await workspace.flip(false)
  assert.match(requests[1], /offset=4/)
  assert.match(requests[2], /offset=1/)
  await all('select')[0].props.onChange({ target: { value: '乙' } })
  assert.equal(workspace.state.page.sheet, '乙')
  profile.value = { rlzy_id: 'B' }
  await tick()
  assert.doesNotMatch(content(), /正文/)
  assert.equal(workspace.state.page, null)
})

test('file manager shows quota, navigates, soft-deletes, and renders only safe Markdown', async t => {
  const calls = []
  const { workspace, content, all } = await mount(t, 'WorkspaceDrawer', { rlzyId: 'A' }, async (path, options) => {
    calls.push([options.method, path])
    if (path.includes('preview')) return Response.json({
      format: 'md', content: [{ text: '**交付** <img src=x>' }], range: { start: 1, end: 1 }, totalUnits: 1,
    })
    return Response.json({ quotaBytes: 2 ** 30, usedBytes: 500, items: [{ kind: 'file', path: 'uploads/a.md', sizeBytes: 500 }] })
  })
  await workspace.browse('uploads')
  assert.match(content(), /500 B \/ 1 GB/)
  assert.equal(all('progress')[0].props.value, 500)
  await workspace.remove('uploads/a.md')
  assert.deepEqual(calls[1], ['DELETE', '/api/v1/files?path=uploads%2Fa.md'])
  await workspace.preview('uploads/a.md')
  assert.match(content(), /<strong>交付<\/strong>/)
  assert.doesNotMatch(content(), /<img/)
})

test('table sorts numbers and filters across object and array rows', async t => {
  const spec = { columns: ['name', { key: 'count', label: '数量' }], rows: [['甲', 15], { name: '乙', count: 2 }] }
  const { all } = await mount(t, 'ViewTable', { spec })
  all('button')[1].props.onClick()
  await tick()
  assert.equal(all('td')[0].text, '乙')
  input(all('input')[0], '甲')
  await tick()
  assert.equal(all('td').length, 2)
  assert.equal(all('td')[0].text, '甲')
})

test('both chart cards export a double-resolution PNG and dispose on unmount', async t => {
  const downloads = []
  let disposed = 0
  globalThis.document = {
    createElement(tag) {
      assert.equal(tag, 'a')
      return { click() { downloads.push([this.download, this.href]) } }
    },
  }
  globalThis.ResizeObserver = class { observe() {} disconnect() {} }
  t.after(() => {
    delete globalThis.document
    delete globalThis.ResizeObserver
  })
  const views = [
    { viewType: 'chart', title: '人数', spec: { type: 'bar', categories: ['A'], series: [{ name: '人数', data: [1] }] } },
    { viewType: 'raw_echarts', title: '趋势', spec: { series: [{ type: 'line', data: [1, 2] }] } },
  ]
  for (const view of views) {
    const { all, click } = await mount(t, 'UiView', { view })
    assert.equal(all('button')[0].props.disabled, false)
    const canvas = all('div').find(el => el.props.role === 'img')
    canvas.dispose = () => { disposed++ }
    canvas.getDataURL = options => {
      assert.deepEqual(options, { type: 'png', pixelRatio: 2, backgroundColor: '#fff' })
      return 'data:image/png;base64,iVBORw0KGgo='
    }
    click('下载 PNG')
    assert.deepEqual(downloads.at(-1), [view.title + '.png', 'data:image/png;base64,iVBORw0KGgo='])
  }
  t.after(() => assert.equal(disposed, 2))
})

test('ordinary business approval allows queued follow-up', async t => {
  const { all, posts } = await session(t, [])
  input(all('textarea')[0], '下一问')
  await submit(all('form').at(-1))
  assert.equal(posts[0][0], '/api/v1/sessions/s/messages')
  assert.equal(posts[0][1].kind, 'FOLLOW_UP')
})

test('idle plan collapses once and presentation keeps the user message plain', async t => {
  const entries = [
    { kind: 'todoPlan', todos: [{ id: 's', title: '完成统计', status: 'completed' }] },
    { kind: 'message', role: 'ASSISTANT', text: '**已生成**' },
    { kind: 'message', role: 'USER', text: '**原文**' },
    { kind: 'fileArtifact', path: 'outputs/a.md', title: '报告', fileName: 'a.md', sizeBytes: 1024 },
    { kind: 'uiView', viewType: 'metrics', title: '汇总', spec: { items: [{ label: '新增', value: 12, delta: '+10%' }] } },
  ].map((entry, seq) => ({ ...entry, position: { seq } }))
  const { content, all } = await session(t, entries, 'IDLE')
  assert.equal(all('progress').length, 1)
  assert.match(content(), /已完成 1\/1/)
  assert.doesNotMatch(content(), /完成统计/)
  all('button').find(item => item.props['aria-expanded'] === false).props.onClick()
  await tick()
  assert.match(content(), /完成统计/)
  assert.match(content(), /<strong>已生成<\/strong>/)
  assert.match(content(), /\*\*原文\*\*/)
  assert.match(content(), /a.md · 1 KB/)
  assert.match(content(), /在线预览/)
  assert.match(content(), /↑ \+10%/)
})

test('plugin catalog and MCP switch reflect local and interactive bindings', async t => {
  const tools = ['LOCAL', 'INTERACTIVE'].map((effectKind, i) => ({
    toolName: ['file_edit', 'ask_user_question'][i], enabled: true, covered: true,
    meta: { effectKind, requiredRoles: [], sensitivity: 'L2', readOnly: i === 1 },
  }))
  const plugins = tools.map((tool, i) => ({
    pluginId: ['workspace.files', 'workspace.common'][i], tools: [{ ...tool, schema: { name: tool.toolName } }],
  }))
  const catalog = await mount(t, 'PluginPanel', { api: async () => plugins })
  assert.match(catalog.content(), /workspace.files/)
  assert.match(catalog.content(), /workspace.common/)
  const scenes = tools.map(tool => ({
    name: tool.toolName, agentId: tool.toolName, tools: [tool], enabled: true, exposed: false, activeRevision: 1, covered: true, allowedRoles: [],
  }))
  const panel = await mount(t, 'McpPanel', { rlzyId: 'A', api: async path => path.endsWith('/scenes') ? scenes : [] })
  assert.deepEqual(panel.all('button').filter(el => el.props.role === 'switch').map(el => el.props.disabled), [true, true])
  assert.match(panel.content(), /不支持无状态 MCP 暴露/)
  assert.doesNotMatch(panel.content(), /需走审批组/)
})
