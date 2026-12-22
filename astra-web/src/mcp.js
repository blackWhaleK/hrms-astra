import { adminPath, queryPath } from './admin.js'
import { chatHref } from './sessionRoutes.js'

export const MCP_SCENES = adminPath('mcp', 'scenes')
export const PAGE_SIZE = 20
export const outcomes = { SUCCESS: '成功', REJECTED: '已拦截', PARKED: '已提交审批', FAILED: '失败' }

export function matchesScene(scene, search) {
  const term = search.trim().toLowerCase()
  const matches = value => value.toLowerCase().includes(term)
  return matches(scene.name) || matches(scene.agentId) || scene.tools.some(tool => matches(tool.toolName))
}

export function exposureIssue(scene) {
  if (!(scene.activeRevision > 0)) return '场景尚未发布'
  if (!scene.enabled) return '场景已停用'
  if (!scene.covered) return '写工具缺少审批兜底规则'
  return ''
}

export function exposureBlock(scene) {
  // 场景停用或审批规则变动后，管理员仍须能撤销原有授权。
  return scene.exposed ? '' : exposureIssue(scene)
}

export function setExposure(api, agentId, enabled) {
  return api(MCP_SCENES + '/' + encodeURIComponent(agentId) + '/exposure', {
    method: 'PUT', body: { enabled },
  })
}

export function auditPath({ agentId, rlzyId, toolName, outcome }, page) {
  return queryPath(adminPath('mcp', 'audits'), {
    agentId: agentId.trim(), rlzy_id: rlzyId.trim(), toolName: toolName.trim(), outcome, page, size: PAGE_SIZE,
  })
}

export function ownedChat(row, rlzyId) {
  if (!row.sessionKey || row.rlzy_id !== rlzyId) return ''
  return chatHref(row)
}
