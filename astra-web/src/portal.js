export const CHAT = Object.freeze({ key: 'chat', title: '智能对话', label: '对话', icon: 'conversation' })

const PORTAL_VIEWS = [
  CHAT,
  { key: 'approvals', title: '审批中心', label: '审批中心', icon: 'approvals' },
  { key: 'trace', title: 'Trace 检视', label: 'Trace 检视', icon: 'trace' },
  { key: 'admin', title: '管理后台', label: '管理后台', icon: 'admin' },
]

export function normalizeRlzyId(value) {
  if (typeof value !== 'string' || value.length > 64 || /[\x00-\x1f\x7f-\x9f]/.test(value)) {
    return ''
  }
  return value.trim()
}

export function parseEntry(search) {
  const query = new URLSearchParams(search)
  return { embedded: query.get('embed') === '1', rlzy_id: normalizeRlzyId(query.get('rlzy_id')) }
}

export function initialIdentity(entry, readRemembered) {
  return entry.rlzy_id || (entry.embedded ? '' : normalizeRlzyId(readRemembered()))
}

export function isDevelopmentPortal(embedded, developmentBuild, hostname) {
  const local = ['localhost', '127.0.0.1', '[::1]'].includes(hostname)
  return !embedded && (developmentBuild || local)
}

export function showDevelopmentSwitcher(developmentPortal, profile) {
  return developmentPortal && profile?.devSwitcher?.enabled === true
}

export function availableViews(embedded, roles = []) {
  if (embedded) return [CHAT]
  return PORTAL_VIEWS.filter(view => view.key !== 'admin' || roles.includes('ADMIN'))
}

export function resolveView(hash, views) {
  return views.find(view => {
    const root = '#/' + view.key
    return root === hash || ((view.key === 'chat' || view.key === 'trace') && hash.startsWith(root + '?'))
  }) ?? CHAT
}
