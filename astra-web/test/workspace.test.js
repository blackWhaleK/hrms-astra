import assert from 'node:assert/strict'
import test from 'node:test'
import { safeMarkdown } from '../src/markdown.js'
import { chartOptions } from '../src/chartOptions.js'
import { timelineRows } from '../src/timelineRows.js'
import { blocksMcp, exposureBlock, effectLabel } from '../src/mcp.js'

test('GFM renders lists, tables, code and explicit safe links only', () => {
  const html = safeMarkdown('# 标题\n\n- **外层**\n  - 子项\n\na|b\n---|---\n1|2\n\n~~~js\n<img>\n~~~\n\n' +
    '[官网](https://example.org/) [本地](http://localhost) [邮箱](mailto:test@example.org)')
  for (const part of ['<h1>', '<strong>', '<table>', '<pre><code>&lt;img&gt;', 'href="mailto:']) assert.ok(html.includes(part))
  assert.equal(html.match(/<ul>/g).length, 2)
  assert.equal(html.match(/href=/g).length, 3)
})

test('raw HTML, image beacons, encoded protocols and quoted attributes stay inert', () => {
  const html = safeMarkdown('<svg onload=alert(1)>\n\n<script>1</script>\n\n<code><img src=x></code>\n\n' +
    '![x](https://example.org/i) [a](jAvAsCrIpT:prompt) [b](data:text/html,a) ' +
    '[c](//bad) [d](java&#x73;cript:alert) [safe](https://example.org/ \'x" onload="evil\')')
  assert.doesNotMatch(html, /<(svg|script|img|code)| onload="evil/i)
  assert.equal(html.match(/href=/g).length, 1)
  assert.match(html, /&quot;/)
})

const series = [{ name: '简历', data: [1, 2] }, { name: '面试', data: [1, 1] }]
const chart = type => chartOptions({ viewType: 'chart', spec: { type, categories: ['一月', '二月'], series } })
test('chart maps structured series into approved options without copying arbitrary fields', () => {
  assert.equal(chart('stacked_bar').series[0].stack, 'total')
  assert.equal(chart('horizontal_bar').yAxis.type, 'category')
  assert.deepEqual(chart('area').series[0].areaStyle, {})
  assert.equal(chart('dual_axis').series[1].yAxisIndex, 1)
  assert.equal(chart('radar').radar.indicator[1].name, '二月')
  assert.equal(chart('donut').series[1].data[0].name, '一月')
  assert.equal(chart('pie').tooltip.renderMode, 'richText')
})

test('raw option rejects unsafe resources, HTML and scripts, strips unknown keys and forces Canvas tooltips', () => {
  const raw = name => chartOptions({ viewType: 'raw_echarts', spec: { option: {
    tooltip: { renderMode: 'html', formatter: '<img>' }, graphic: {}, series: [{ type: 'scatter', name, data: [[2, 3]] }],
  } } })
  const option = raw('分布')
  assert.deepEqual(option.tooltip, { renderMode: 'richText', confine: true })
  assert.equal(option.graphic, undefined)
  for (const unsafe of ['image://https://example.org', '//tracker', 'url(x)', '<b>x</b>', 'data:image/', () => 1]) {
    assert.throws(() => raw(unsafe))
  }
})

test('only explicit presentation produces a card, plan updates stay outside the scrolling rows', () => {
  const entries = [
    { kind: 'toolProgress', toolName: 'file_write', toolUseId: 'a', status: 'STARTED' },
    { kind: 'toolProgress', toolName: 'file_write', toolUseId: 'a', status: 'COMPLETED' },
    { kind: 'toolProgress', toolName: 'todo_write' }, { kind: 'todoPlan' }, { kind: 'fileArtifact' },
  ].map((entry, seq) => ({ ...entry, position: { seq } }))
  assert.deepEqual(timelineRows({ entries }, new Map()).map(row => row.kind), ['toolProgress', 'fileArtifact'])
})

test('stateless MCP checks frozen effects even with disabled plugins and keeps withdrawal available', () => {
  for (const effectKind of ['LOCAL', 'INTERACTIVE']) {
    const meta = { effectKind }
    const scene = { tools: [{ meta, enabled: false }], activeRevision: 1, enabled: true, covered: true }
    assert.ok(blocksMcp(meta))
    assert.match(exposureBlock(scene), /无状态 MCP/)
    assert.equal(exposureBlock({ ...scene, exposed: true }), '')
    assert.doesNotMatch(effectLabel(meta), /只读|审批/)
  }
  assert.match(exposureBlock({ blockedTools: ['file_edit'] }), /无状态 MCP/)
})

test('chart labels allow numeric ranges but reject HTML and resource and script forms', () => {
  for (const viewType of ['chart', 'raw_echarts']) {
    const option = name => chartOptions({ viewType, spec: {
      type: 'bar', categories: [name], series: [{ type: 'bar', name, data: [1] }],
    } })
    for (const label of ['<3年', '>5年', '同比 > 10%']) assert.equal(option(label).series[0].name, label)
    for (const value of ['IMAGE:', 'http:', 'https:', 'javascript :', 'data:', 'file:', 'blob:', '//',
      'url (', 'function(', 'x => x', '<A', '<!', '</']) assert.throws(() => option(value))
  }
})
