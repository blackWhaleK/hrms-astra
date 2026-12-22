const labels = {
  PENDING: '待审批',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  EXPIRED: '已过期',
  CONSUMED: '已通过',
}

export function approvalLabel(status) {
  return Object.hasOwn(labels, status) ? labels[status] : '状态待同步'
}

const tools = {
  recruit_recent_resumes: '查询近一个月简历',
  hr_policy_search: '检索人事制度',
  hr_payslip: '查询本人工资条',
  hr_my_profile: '查询本人档案',
  hr_leave_apply: '请假申请',
  hr_leave_balance: '查询假期余额',
  hr_leave_records: '查询请假记录',
  hr_attendance_correction_apply: '补卡申请',
  hr_attendance_records: '查询考勤记录',
  hr_contact_update: '更新联系方式',
  hr_onboarding_create: '入职申请',
  hr_transfer_apply: '调岗申请',
}

export function toolLabel(name) {
  if (Object.hasOwn(tools, name)) return tools[name]
  return name || '工具调用'
}
