// 按稳定标识提供示例问题，后台改名或调序不改变场景绑定。
const presets = new Map([
  ['hr-self-service', ['user', '查年假余额', '查看考勤记录', '查询休假制度']],
  ['hr-manager-copilot', ['team', '汇总团队考勤', '查询部门人员', '查看本月请假']],
  ['hr-bp-workbench', ['office', '查询员工档案', '查看部门编制', '查找人事制度']],
  ['recruit-talent', ['case', '分析简历投递趋势', '筛选前端简历', '按岗位汇总简历']],
])

export function sceneIcon(id) {
  return presets.get(id)?.[0] ?? 'layers'
}

export function suggestions(agent) {
  if (!agent) return []
  return presets.get(agent.agentId)?.slice(1) ?? [agent.name + '可以帮我做什么？']
}
