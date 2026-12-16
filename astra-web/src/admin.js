import { lineDiff } from './lineDiff.js'
import { compareTraceRequests, stableJson } from './traceDiff.js'

export const ADMIN_SECTIONS = Object.freeze([
  ['agents', 'Agent 编排'], ['plugins', '代码插件'], ['tools', 'HTTP 工具'], ['mcp', 'MCP 对外暴露'],
  ['skills', 'Skill 技能库'], ['approval', '审批配置'], ['policies', 'HR 制度库'],
  ['reconcile', '人工对账'], ['usage', '用量统计'], ['audit', '审计日志'],
])

const ADMIN_HASH = '#/admin'
export const ROLES = ['EMPLOYEE', 'MANAGER', 'HRBP', 'ADMIN']

export function adminSection(hash) {
  const section = hash.startsWith(ADMIN_HASH + '?')
    ? new URLSearchParams(hash.slice(ADMIN_HASH.length + 1)).get('section') : null
  return ADMIN_SECTIONS.some(([key]) => key === section) ? section : 'agents'
}

export function adminHref(section) {
  return section && section !== 'agents' ? ADMIN_HASH + '?' + new URLSearchParams({ section }) : ADMIN_HASH
}

export function adminPath(resource, id, operation) {
  return '/admin/' + [resource, id, operation].filter(part => part != null).map(encodeURIComponent).join('/')
}

export function catalogPath(type, id, operation) {
  const resource = type === 'tools' ? 'declarative-tools' : type
  return adminPath(resource, id, operation)
}

export function queryPath(path, query) {
  const parameters = new URLSearchParams()
  for (const [key, value] of Object.entries(query)) {
    if (value != null && value !== '') parameters.set(key, value)
  }
  return path + (parameters.size ? '?' + parameters : '')
}

export function adminError(error) {
  if (error?.missingCoverage?.length) {
    const tools = error.missingCoverage.map(item => item.toolName + (item.agentId ? ' / ' + item.agentId : ''))
    return '缺少审批兜底：' + tools.join('、')
  }
  if (error?.status === 409) return '配置已变化或存在冲突，请刷新后重试。'
  if (error?.status === 403) return '当前身份没有权限执行此操作。'
  if (error?.status === 400) return '请检查字段格式和必填项。'
  if (error?.status === 404) return '此配置或修订已不可用。'
  if (error instanceof SyntaxError) return '请检查输入的 JSON 格式。'
  return '管理请求未完成，请稍后重试。'
}

export function parseObject(value) {
  const parsed = JSON.parse(value)
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) throw new SyntaxError()
  return parsed
}

export function catalogDraft(type, row, revision = null) {
  if (revision) {
    if (type === 'agents') {
      return {
        persona: revision.persona,
        primaryModel: revision.model.primaryModel,
        maxSteps: revision.model.maxSteps,
        streaming: revision.model.streaming,
        tools: revision.preview.toolSnapshots.map(tool => tool.name),
        skills: revision.boundSkills.map(skill => skill.skillId),
      }
    }
    if (type === 'skills') {
      return { description: revision.description, markdownBody: revision.markdownBody, activationMode: revision.activationMode }
    }
    return {
      description: revision.description, inputSchema: revision.inputSchema,
      meta: revision.metaSpec, http: revision.httpSpec,
    }
  }
  if (row?.draft) return JSON.parse(JSON.stringify(row.draft))
  if (type === 'agents') return { persona: '', primaryModel: '', maxSteps: 8, streaming: true, tools: [], skills: [] }
  if (type === 'skills') return { description: '', markdownBody: '', activationMode: 'ON_DEMAND' }
  return {
    description: '', inputSchema: { type: 'object', properties: {}, additionalProperties: false },
    meta: { readOnly: true, outward: false, destructive: false, sensitivity: 'L1', replay: 'SAFE',
      requiredRoles: [...ROLES], verifiesTools: [], deferLoading: 'AUTO', invalidArgumentLimit: 2 },
    http: { method: 'GET', pathTemplate: '/internal/api/', queryMap: {}, bodyTemplate: null,
      responseJsonPath: '$', maskFields: {}, summaryTemplate: null },
  }
}

function jsonGroup(title, from, to) {
  const diff = lineDiff(stableJson(from), stableJson(to))
  return { id: title, title, status: diff.rows.some(row => row.type !== 'same') ? 'changed' : 'same', ...diff }
}

export function catalogDiff(type, from, to) {
  if (type === 'agents') {
    const promptGroups = compareTraceRequests(
      { promptSections: from.preview.promptSections, disclosedTools: [], toolSchemas: [] },
      { promptSections: to.preview.promptSections, disclosedTools: [], toolSchemas: [] },
    ).prompts
    return [...promptGroups, jsonGroup('工具快照', from.preview.toolSnapshots, to.preview.toolSnapshots),
      jsonGroup('绑定技能', from.boundSkills, to.boundSkills), jsonGroup('模型参数', from.model, to.model)]
  }
  if (type === 'skills') {
    const diff = lineDiff(from.markdownBody, to.markdownBody)
    const fields = revision => ({ description: revision.description, activationMode: revision.activationMode })
    return [{ id: 'body', title: '技能正文', status: from.markdownBody === to.markdownBody ? 'same' : 'changed', ...diff },
      jsonGroup('技能配置', fields(from), fields(to))]
  }
  return [jsonGroup('工具配置', catalogDraft(type, null, from), catalogDraft(type, null, to))]
}

export function formatTime(value) {
  if (!value) return '—'
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'short',
  }).format(new Date(value))
}

export function draftEditor(type, row, revision) {
  const draft = catalogDraft(type, row, revision)
  if (type !== 'tools') return draft
  const toRows = values => Object.entries(values ?? {}).map(([key, value], id) => ({ id, key, value }))
  return {
    description: draft.description,
    meta: draft.meta,
    http: draft.http,
    schemaText: stableJson(draft.inputSchema),
    bodyText: draft.http.bodyTemplate == null ? '' : stableJson(draft.http.bodyTemplate),
    queryRows: toRows(draft.http.queryMap),
    maskRows: toRows(draft.http.maskFields),
  }
}

export function editorDraft(type, editor) {
  if (type !== 'tools') return editor
  const { description, meta, http, schemaText, bodyText, queryRows, maskRows } = editor
  const toRecord = rows => {
    const keys = rows.map(row => row.key)
    if (!keys.every(Boolean) || new Set(keys).size !== keys.length) throw new SyntaxError()
    return Object.fromEntries(rows.map(({ key, value }) => [key, value]))
  }
  return {
    description, meta, inputSchema: parseObject(schemaText),
    http: {
      ...http,
      queryMap: toRecord(queryRows),
      maskFields: toRecord(maskRows),
      bodyTemplate: http.method === 'POST' && bodyText.trim() ? JSON.parse(bodyText) : null,
      summaryTemplate: http.summaryTemplate?.trim() || null,
    },
  }
}
