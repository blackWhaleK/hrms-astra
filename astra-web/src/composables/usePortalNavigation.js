import { computed, onMounted, onUnmounted, ref, watchEffect } from 'vue'
import { availableViews, resolveView } from '../portal.js'
import { adminHref, adminSection } from '../admin.js'
import { chatHref, chatSelection, traceHref, traceSelection } from '../sessionRoutes.js'

export function usePortalNavigation(embedded, profile) {
  const hash = ref(window.location.hash)
  const views = computed(() => availableViews(embedded, profile.value?.roles))
  const activeView = computed(() => resolveView(hash.value, views.value))
  const selection = computed(() => chatSelection(hash.value))
  const traceSessionKey = computed(() => traceSelection(hash.value))
  const adminPage = computed(() => activeView.value.key === 'admin' ? adminSection(hash.value) : '')

  function updateHash() {
    hash.value = window.location.hash
  }

  watchEffect(() => {
    const requested = hash.value
    const next = canonicalHash(activeView.value.key)
    if (requested === '' || ((profile.value || embedded) && requested !== next)) {
      window.history.replaceState(window.history.state, '', next)
      hash.value = next
    }
  })

  onMounted(() => window.addEventListener('hashchange', updateHash))
  onUnmounted(() => window.removeEventListener('hashchange', updateHash))

  function canonicalHash(view) {
    if (view === 'chat') return chatHref(selection.value)
    if (view === 'trace') return traceHref(traceSessionKey.value)
    if (view === 'admin') return adminHref(adminPage.value)
    return '#/' + view
  }

  function clearSessionSelection() {
    if (!selection.value.sessionKey && !traceSessionKey.value) return
    window.history.replaceState(window.history.state, '', '#/' + activeView.value.key)
    updateHash()
  }

  return { views, activeView, selection, traceSessionKey, adminPage, clearSessionSelection }
}
