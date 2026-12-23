import test from 'node:test'
import assert from 'node:assert/strict'
import { collect, tick, submit, input, mount } from '../test-support/mount.js'
import { splitAttachments } from '../src/timelineRows.js'

const agents = [
  { agentId: 'hr-self-service', name: '员工自助场景' },
  { agentId: 'recruit-talent', name: '招聘管理场景' },
]
const modelProviders = [
  { providerId: 'a', label: '模型甲', model: 'model-a' },
  { providerId: 'b', label: '模型乙', model: 'model-b' },
]
const identity = { rlzy_id: 'A', name: '林悦' }
const owned = { agentId: agents[0].agentId, title: '上次会话', sessionKey: 's' }
const file = { path: 'outputs/报告.md', kind: 'file', fileName: '报告.md', sizeBytes: 512, format: 'md' }
const textOf = el => collect(el).map(child => child.text).join('').trim()

async function portal(t, options = {}) {
  const listeners = {}
  const streams = {}
  const calls = []
  const profile = {
    ...identity, agents, roles: ['ADMIN'], pendingApprovals: 2, modelProviders,
    devSwitcher: { enabled: true, identities: [identity] }, ...options.profile,
  }
  const location = {
    hash: options.hash ?? '#/chat', search: '?rlzy_id=A' + (options.embed ? '&embed=1' : ''), hostname: 'localhost',
  }
  const screen = { matches: !!options.narrow }
  globalThis.window = {
    location, matchMedia: () => screen, confirm: () => false,
    addEventListener(name, fn) { listeners[name] = fn },
    removeEventListener(name) { delete listeners[name] },
    history: { replaceState(state, title, hash) { location.hash = hash } },
  }
  globalThis.document = { querySelector: () => null, getElementById: options.byId }
  globalThis.EventSource = class {
    constructor(url) { streams[url.split('?')[0]] = this }
    addEventListener(name, fn) { this[name] = fn }
    close() { this.closed = true }
  }
  const view = await mount(t, 'Portal', {}, async (path, init) => {
    const body = init.body && JSON.parse(init.body)
    calls.push({ path, body, method: init.method })
    if (path.endsWith('/me')) return Response.json(profile)
    if (path.includes('/sessions?')) return Response.json(options.page?.(path) ?? [owned])
    if (path.endsWith('/sessions')) return Response.json({ ...body, sessionKey: 'created' }, { status: 201 })
    if (path.endsWith('/timeline')) return Response.json({
      sessionKey: 's', headSeq: 8, runState: options.runState ?? 'IDLE', entries: options.entries ?? [],
    })
    if (path.endsWith('/s')) return Response.json({ ...owned, loopId: options.loopId })
    if (path.includes('/files/preview')) {
      return Response.json({ format: 'md', content: ['报告正文'], range: { start: 1, end: 1 }, totalUnits: 1 })
    }
    if (path.includes('/files?')) return Response.json({ usedBytes: 512, quotaBytes: 2 ** 30, items: [file] })
    if (path.endsWith('/messages') && options.loseReceipt) {
      options.loseReceipt = false
      throw new Error('连接中断')
    }
    return Response.json({ accepted: true, requested: true })
  })
  t.after(() => {
    delete globalThis.window
    delete globalThis.document
    delete globalThis.EventSource
  })
  const control = (label, type = 'button') => view.all(type).find(el => el.props['aria-label'] === label)
  const press = label => view.all('button').find(el => textOf(el).startsWith(label)).props.onClick()
  const select = (label, value) => control(label, 'select').props.onChange({ target: { value } })
  const shortcut = (key, shiftKey = false) => listeners.keydown({ key, metaKey: true, shiftKey, preventDefault() {} })
  const posts = () => calls.filter(call => call.method === 'POST')
  return { ...view, location, calls, streams, control, press, select, shortcut, posts }
}

test('portal keeps approval SSE, admin, development switcher, collapse and new-chat shortcut', async t => {
  const { all, control, streams, content, shortcut } = await portal(t)
  assert.equal(all('aside').length, 1)
  assert.ok(control('管理后台', 'a'))
  assert.match(content(), /开发身份/)
  const approvals = all('a').find(el => el.props.href === '#/approvals')
  assert.match(textOf(approvals), /审批中心.*待办2/)
  streams['/api/v1/me/stream'].pending_approvals({ data: '{"pendingApprovals":7}' })
  control('收起侧栏').props.onClick()
  await tick()
  assert.match(textOf(approvals), /待办7/)
  assert.match(all('div')[0].props.class, /collapsed/)
  control('展开侧栏').props.onClick()
  const editor = all('textarea')[0]
  input(editor, '保留在本页')
  shortcut('O', true)
  await tick()
  assert.notEqual(all('textarea')[0], editor)
  assert.doesNotMatch(all('div')[0].props.class, /collapsed/)
})

test('search shortcut matches titles beyond the first page and narrow sidebar uses drawer', async t => {
  const page = path => path.includes('offset=50') ? [owned] :
    Array.from({ length: 50 }, (_, i) => ({ title: '标题' + i, sessionKey: String(i) }))
  const { all, shortcut, calls, control } = await portal(t, { narrow: true, page, profile: { roles: ['EMPLOYEE'] } })
  assert.equal(control('管理后台', 'a'), undefined)
  control('展开侧栏').props.onClick()
  await tick()
  assert.match(all('div')[0].props.class, /drawer-open/)
  shortcut('k')
  input(control('搜索会话', 'input'), '上次')
  await tick()
  const dialog = all('dialog').find(el => el.open)
  assert.doesNotMatch(all('div')[0].props.class, /drawer-open/)
  assert.match(textOf(dialog), /上次会话/)
  assert.doesNotMatch(textOf(dialog), /标题/)
  assert.equal(calls.filter(call => call.path.includes('offset=50')).length, 1)
})

test('embedded welcome changes prompts, preserves draft and ignores IME and Shift+Enter', async t => {
  const { all, content, select, control, posts, location, press } = await portal(t, { embed: true })
  assert.equal(all('aside').length, 0)
  assert.ok(control('我的文件') && control('搜索会话') && control('新对话'))
  assert.match(content(), /林悦，今天想先处理什么？.*查年假余额/)
  select('选择场景', 'recruit-talent')
  await tick()
  assert.doesNotMatch(content(), /查年假余额/)
  press('分析简历投递趋势')
  await tick()
  const editor = all('textarea')[0]
  assert.ok(editor.focused)
  select('切换模型', 'b')
  await tick()
  for (const event of [{ shiftKey: true }, { isComposing: true }, { keyCode: 229 }]) {
    editor.props.onKeydown({ key: 'Enter', ...event })
  }
  assert.equal(posts().length, 0)
  await editor.props.onKeydown({ key: 'Enter', preventDefault() {} })
  assert.deepEqual(posts().map(call => call.path), ['/api/v1/sessions', '/api/v1/sessions/created/messages'])
  assert.equal(posts()[0].body.agentId, 'recruit-talent')
  assert.equal(posts()[1].body.text, '分析简历投递趋势')
  assert.equal(posts()[1].body.modelProvider, 'b')
  assert.equal(location.hash, '#/chat?session=created')
})

test('reference-only first send reuses the session and command after lost acknowledgement', async t => {
  const { press, all, posts, control, content, select } = await portal(t, { loseReceipt: true })
  control('添加附件').props.onClick({ currentTarget: control('添加附件') })
  await tick()
  press('从我的文件选择')
  await tick()
  press('添加附件')
  await tick()
  await submit(all('form')[0])
  assert.match(content(), /重试发送/)
  select('切换模型', 'b')
  press('招聘管理场景')
  await tick()
  await submit(all('form')[0])
  assert.equal(posts().length, 3)
  assert.equal(posts()[1].body.text, '')
  assert.deepEqual(posts()[1].body.attachments, [file.path])
  assert.deepEqual(posts()[1], posts()[2])
})

test('mixed local and existing files send only paths and reject a batch above the limit', async t => {
  const { press, all, control, content, posts } = await portal(t)
  const local = all('input').find(el => el.props.type === 'file')
  const old = globalThis.XMLHttpRequest
  t.after(() => { globalThis.XMLHttpRequest = old })
  let uploads = 0
  globalThis.XMLHttpRequest = class {
    upload = {}
    open() {}
    setRequestHeader() {}
    send() {
      uploads++
      this.response = { path: 'uploads/报告.md', fileName: '报告.md' }
      this.status = 201
      this.onload()
      this.onloadend()
    }
  }
  const menu = async label => {
    control('添加附件').props.onClick({ currentTarget: control('添加附件') })
    await tick()
    press(label)
    await tick()
  }
  input(all('textarea')[0], '比较两份文件')
  await menu('从我的文件选择')
  press('添加附件')
  await tick()
  await menu('从我的文件选择')
  assert.equal(all('button').find(el => textOf(el) === '已添加').props.disabled, true)
  control('关闭').props.onClick()
  await tick()
  local.click = () => { local.chosen = true }
  await menu('从本机上传')
  assert.ok(local.chosen)
  local.files = Array(20).fill(new File(['private'], '报告.md'))
  await local.props.onChange()
  await tick()
  assert.equal(uploads, 0)
  assert.match(content(), /还可添加 19 个附件/)
  local.files = local.files.slice(0, 1)
  await local.props.onChange()
  await submit(all('form')[0])
  assert.equal(uploads, 1)
  assert.deepEqual(posts()[1].body.attachments, ['outputs/报告.md', 'uploads/报告.md'])
  assert.equal(posts()[1].body.text, '比较两份文件')
  assert.doesNotMatch(JSON.stringify(posts()), /private/)
})

test('existing session keeps its scene until opening a separate conversation, with portal-only trace', async t => {
  const { all, select, location, posts } = await portal(t, { hash: '#/chat?session=s' })
  const label = '场景已锁定，选择其他场景将开启新对话'
  assert.ok(all('a').some(link => link.props.href === '#/trace?session=s'))
  select(label, 'recruit-talent')
  assert.equal(location.hash, '#/chat?session=s')
  window.confirm = message => message.includes('开启“招聘管理场景”新对话')
  select(label, 'recruit-talent')
  assert.equal(location.hash, '#/chat')
  assert.deepEqual(posts(), [])
})

test('embedded MCP session stays read-only with the focused approval and without trace or switcher', async t => {
  let focused = false
  const { all, content } = await portal(t, {
    embed: true, hash: '#/chat?session=s&decision=d', loopId: 'astra.mcp', runState: 'PARKED',
    entries: [{ kind: 'approval', decisionId: 'd', status: 'PENDING', toolName: 'hr_leave_apply', position: { seq: 1 } }],
    byId: id => id === 'chat-approval-d' ? { focus() { focused = true }, scrollIntoView() {} } : null,
  })
  assert.ok(focused)
  assert.ok(all('article').some(item => item.props.class.includes('focused-approval')))
  assert.match(content(), /MCP 写操作会话仅供查看/)
  assert.equal(all('textarea').length, 0)
  assert.equal(all('select').length, 0)
  assert.ok(!all('a').some(link => link.props.href.startsWith('#/trace')))
})

test('running controls preserve STEER, next-turn selection, cancellation and lock notice', async t => {
  const { all, select, content, posts, press } = await portal(t, { hash: '#/chat?session=s', runState: 'RUNNING' })
  input(all('textarea')[0], '补充')
  select('切换模型', 'b')
  await tick()
  assert.match(content(), /当前回合已锁定原模型/)
  await submit(all('form').at(-1))
  assert.equal(posts()[0].body.kind, 'STEER')
  assert.equal(posts()[0].body.modelProvider, undefined)
  select('运行中发送方式', 'FOLLOW_UP')
  input(all('textarea')[0], '下一问')
  await submit(all('form').at(-1))
  assert.equal(posts()[1].body.kind, 'FOLLOW_UP')
  assert.equal(posts()[1].body.modelProvider, 'b')
  await press('取消回合')
  assert.equal(posts()[2].path, '/api/v1/sessions/s/cancel')
})

test('only genuine suffix shape produces a preview chip and assistant footnotes use recorded data', async t => {
  const metadata = '\n\n' + JSON.stringify({ attachments: [file] })
  for (const raw of ['正文' + metadata + '结尾', metadata.replace('outputs/', '../'), '\n\n{"attachments":[1]}']) {
    assert.deepEqual(splitAttachments(raw), { text: raw, attachments: [] })
  }
  const { all, content, control, calls, press } = await portal(t, {
    embed: true, hash: '#/chat?session=s', profile: { modelProviders: modelProviders.slice(0, 1) },
    entries: [
      { kind: 'message', role: 'USER', position: { seq: 1 }, text: '原文' + metadata },
      { kind: 'message', role: 'ASSISTANT', position: { seq: 2 }, text: '**结果**', model: 'old-model', elapsedMs: 8600 },
    ],
  })
  assert.equal(control('切换模型', 'select'), undefined)
  assert.match(content(), /原文.*报告.md.*old-model · 用时 8.6 秒/s)
  assert.doesNotMatch(content(), /attachments/)
  let copied
  Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText(text) { copied = text } } })
  t.after(() => { delete navigator.clipboard })
  await control('复制回复').props.onClick()
  assert.equal(copied, '**结果**')
  press('报告.md')
  await tick()
  assert.ok(calls.some(call => call.path.startsWith('/api/v1/files/preview?path=outputs%2F')))
  assert.match(content(), /报告正文/)
  assert.equal(all('dialog').filter(dialog => dialog.open).length, 1)
})
