export class ApiError extends Error {
  constructor(status, code, faultSeq, coverage) {
    super('请求失败 (' + status + ')')
    this.status = status
    this.code = code
    if (status === 409 && Array.isArray(coverage)) this.missingCoverage = coverage
    if (status === 409 && code === 'E_LEDGER_INTEGRITY' && Number.isSafeInteger(faultSeq) && faultSeq > 0) {
      this.faultSeq = faultSeq
    }
  }
}

export function createApi(rlzyId, request = fetch) {
  return async (path, { method = 'GET', body, signal, binary = false } = {}) => {
    const headers = { 'X-Rlzy-Id': rlzyId }
    if (body !== undefined) headers['Content-Type'] = 'application/json'
    const response = await request('/api/v1' + path, {
      method, headers, body: body === undefined ? undefined : JSON.stringify(body),
      signal, cache: 'no-store',
    })
    if (!response.ok) {
      const failure = await response.json().catch(() => null)
      throw new ApiError(response.status, failure?.code, failure?.detail?.faultSeq, failure?.detail?.missingApprovalCoverage)
    }
    if (binary) return response.blob()
    return response.status === 204 ? null : response.json()
  }
}

export function sessionPath(sessionKey) {
  return '/sessions/' + encodeURIComponent(sessionKey)
}
