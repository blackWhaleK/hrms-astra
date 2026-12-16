import { adminPath, queryPath } from './admin.js'
import { chatHref } from './sessionRoutes.js'

export const MCP_TOOLS = adminPath('mcp', 'tools')
export const PAGE_SIZE = 20
export const outcomes = { SUCCESS: '成功', REJECTED: '已拦截', PARKED: '已提交审批', FAILED: '失败' }

export function exposureBlock(tool) {
  // 即使底层插件已停用，仍应允许管理员撤销原有授权。
  if (tool.exposed) return ''
  if (!tool.enabled) return '请先启用工具或插件'
  if (!tool.covered) return '请先配置可用的兜底审批规则'
  return ''
}

export function setExposure(api, name, enabled) {
  return api(MCP_TOOLS + '/' + encodeURIComponent(name) + '/exposure', {
    method: 'PUT', body: { enabled },
  })
}

export function auditPath({ rlzyId, toolName, outcome }, page) {
  return queryPath(adminPath('mcp', 'audits'), {
    rlzy_id: rlzyId.trim(), toolName: toolName.trim(), outcome, page, size: PAGE_SIZE,
  })
}

export function ownedChat(row, rlzyId) {
  if (!row.sessionKey || row.rlzy_id !== rlzyId) return ''
  return chatHref(row)
}
