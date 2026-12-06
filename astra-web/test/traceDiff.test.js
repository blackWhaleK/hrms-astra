import assert from 'node:assert/strict'
import { test } from 'node:test'
import { lineDiff } from '../src/lineDiff.js'
import { compareTraceRequests, stableJson } from '../src/traceDiff.js'

test('LCS can reconstruct both versions with stable numbers and repeated lines', () => {
  const before = '开头\n重复\n删除\n重复\n结尾'
  const after = '开头\n重复\n重复\n新增\n结尾'
  const { rows, coarse } = lineDiff(before, after)
  assert.equal(coarse, false)
  assert.deepEqual(rows.map(({ type, oldLine, newLine }) => [type, oldLine, newLine]), [
    ['same', 1, 1], ['same', 2, 2], ['remove', 3, null], ['same', 4, 3], ['add', null, 4], ['same', 5, 5],
  ])
  assert.equal(rows.filter(row => row.type !== 'add').map(row => row.text).join('\n'), before)
  assert.equal(rows.filter(row => row.type !== 'remove').map(row => row.text).join('\n'), after)
})

test('empty input, CRLF and trailing newline are treated consistently', () => {
  assert.deepEqual(lineDiff('', '').rows, [])
  assert.deepEqual(lineDiff('', '一行').rows, [{ type: 'add', text: '一行', oldLine: null, newLine: 1 }])
  assert.deepEqual(lineDiff('a\r\nb\r\n', 'a\nb\n').rows.map(row => row.type), ['same', 'same', 'same'])
  assert.deepEqual(lineDiff('a\n', 'a').rows.map(row => row.type), ['same', 'remove'])
})

test('large divergent blocks bound LCS storage while preserving common edges', () => {
  const before = ['same start', ...Array(1500).fill('old'), 'same end'].join('\n')
  const after = ['same start', ...Array(1500).fill('new'), 'same end'].join('\n')
  const { rows, coarse } = lineDiff(before, after)
  assert.equal(coarse, true)
  assert.equal(rows.length, 3002)
  assert.equal(rows[0].type, 'same')
  assert.equal(rows.at(-1).type, 'same')
  assert.equal(rows.filter(row => row.type === 'remove').length, 1500)
})

test('comparison aligns segments across revision changes and reports disclosed tool changes', () => {
  const part = (revision, text, source = 'agent') => ({ name: 'agent.persona', source, revision, text })
  const schema = (name, inputSchema) => ({ name, inputSchema })
  const before = {
    promptSections: [part('1', '旧\n<em>内容</em>'), part('2', '插件', 'plugin')],
    disclosedTools: ['search', 'remove', 'legacy'],
    toolSchemas: [schema('search', { required: ['q'], type: 'object' }), schema('remove', {})],
  }
  const after = {
    promptSections: [part('2', '新\n<em>内容</em>'), part('3', '插件', 'plugin')],
    disclosedTools: ['search', 'new', 'legacy'],
    toolSchemas: [schema('search', { type: 'object', required: ['q'] }), schema('new', {})],
  }
  const { prompts, tools } = compareTraceRequests(before, after)
  assert.deepEqual(prompts.map(part => part.status), ['changed', 'same'])
  assert.equal(prompts[0].left.revision, '1')
  assert.equal(prompts[0].right.revision, '2')
  assert.equal(prompts[0].rows.at(-1).text, '<em>内容</em>')
  assert.deepEqual(tools.map(tool => [tool.title, tool.status]), [
    ['search', 'same'], ['remove', 'removed'], ['legacy', 'missing'], ['new', 'added'],
  ])
  assert.notEqual(stableJson({ oneOf: [1, 2] }), stableJson({ oneOf: [2, 1] }))
})
