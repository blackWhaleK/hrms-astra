export function approvalAnswer(item, approve, reason) {
  return { approve, expectedRevision: item.revision, reason: reason.trim() || null }
}

export function approvalError(failure) {
  if (failure.status === 409 && failure.code === 'E_VERIFICATION_REQUIRED') {
    return '审批状态已变化或已过期，列表已请求刷新。'
  }
  if (failure.status === 403 && failure.code === 'E_FORBIDDEN') {
    return '当前身份无法作答，可能是禁止自批或审批资格已变更。'
  }
  return '审批提交失败，请刷新状态后重试。'
}
