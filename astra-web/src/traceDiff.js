import { lineDiff } from './lineDiff.js'

export function stableJson(value) {
  return JSON.stringify(value, (_, node) => {
    if (node === null || typeof node !== 'object' || Array.isArray(node)) return node
    return Object.fromEntries(Object.keys(node).sort().map(key => [key, node[key]]))
  }, 2)
}

function promptSections(request) {
  const occurrences = new Map()
  return new Map(request.promptSections.map(part => {
    const group = JSON.stringify([part.name, part.source])
    const index = occurrences.get(group) ?? 0
    occurrences.set(group, index + 1)
    return [group + ':' + index, {
      title: part.name, source: part.source, revision: part.revision, text: part.text,
    }]
  }))
}

function toolSchemas(request) {
  const schemas = new Map(request.toolSchemas.map(tool => [tool.name, tool]))
  return new Map(request.disclosedTools.map(name => {
    const tool = schemas.get(name)
    return [name, { title: name, text: tool?.inputSchema == null ? null : stableJson({
      description: tool.description, inputSchema: tool.inputSchema,
    }) }]
  }))
}

function compareEntries(before, after) {
  return Array.from(new Set([...before.keys(), ...after.keys()]), id => {
    const left = before.get(id)
    const right = after.get(id)
    const item = { id, title: (right ?? left).title, source: (right ?? left).source, left, right }
    if ((left && left.text == null) || (right && right.text == null)) return { ...item, status: 'missing' }
    const diff = lineDiff(left?.text ?? '', right?.text ?? '')
    let status = 'same'
    if (!left) status = 'added'
    else if (!right) status = 'removed'
    else if (diff.rows.some(row => row.type !== 'same')) status = 'changed'
    return { ...item, status, ...diff }
  })
}

export function compareTraceRequests(before, after) {
  return {
    prompts: compareEntries(promptSections(before), promptSections(after)),
    tools: compareEntries(toolSchemas(before), toolSchemas(after)),
  }
}
