import { normalizeRlzyId } from './portal.js'

const ME = '/api/v1/me'
const DEVELOPMENT_IDENTITIES = ME + '/dev-identities'
const UNAUTHORIZED = 401
const FORBIDDEN = 403

/**
 * 保持首个请求为真实身份探测。自举端点只在本地开发入口收到 401 后调用，
 * 候选身份是否可用仍由后端开关和模拟网关共同决定。
 */
export async function loadPortalSession({ embedded, candidate, development, remembered, verifyCandidate, signal },
  request = fetch) {
  if (embedded && !candidate) return { kind: 'missing-embedded' }

  const options = { cache: 'no-store', signal }
  let result = await readProfile(request, options, candidate)
  if (remembered && (result.response.status === UNAUTHORIZED
      || (result.response.ok && result.profile?.devSwitcher?.enabled !== true))) {
    // 开发开关改变后，历史模拟身份失效，重新允许 HRMS 代理提供身份。
    result = await readProfile(request, options)
  }
  const { response, profile } = result
  if (response.ok) {
    if (!normalizeRlzyId(profile?.rlzy_id) || !Array.isArray(profile.roles)) {
      return { kind: 'unavailable' }
    }
    // iframe 的人事标识由嵌入方指定，遇到不一致时不显示资料，也不建立订阅。
    if ((embedded || verifyCandidate) && profile.rlzy_id !== candidate) {
      return { kind: 'identity-mismatch' }
    }
    if (verifyCandidate && profile.devSwitcher?.enabled !== true) return { kind: 'unauthorized' }
    return { kind: 'ready', profile }
  }

  if (!embedded && !verifyCandidate && development && response.status === UNAUTHORIZED) {
    const choices = await request(DEVELOPMENT_IDENTITIES, options)
    if (choices.ok) {
      const identities = await choices.json()
      if (Array.isArray(identities) && identities.length > 0) return { kind: 'choose', identities }
    }
  }
  if (response.status === UNAUTHORIZED || response.status === FORBIDDEN) return { kind: 'unauthorized' }
  return { kind: 'unavailable' }
}


async function readProfile(request, options, candidate) {
  const headers = candidate ? { 'X-Rlzy-Id': candidate } : undefined
  const response = await request(ME, { ...options, headers })
  return { response, profile: response.ok ? await response.json() : undefined }
}
