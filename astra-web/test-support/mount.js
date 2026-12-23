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
    type, text, focus() { this.focused = true }, props: {}, children: [], options: [],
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
  insertStaticContent(html, parent, anchor) {
    const child = node('static')
    child.parent = parent
    parent.children.splice(anchor ? parent.children.indexOf(anchor) : parent.children.length, 0, child)
    return [child, child]
  },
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

export { collect, tick, submit, input, mount }
