import { computed, onMounted, onUnmounted, ref, watchEffect } from 'vue'
import { availableViews, resolveView } from '../portal.js'
import { chatHref, chatSelection } from '../chatRoute.js'

export function usePortalNavigation(embedded, profile) {
  const hash = ref(window.location.hash)
  const views = computed(() => availableViews(embedded, profile.value?.roles))
  const activeView = computed(() => resolveView(hash.value, views.value))
  const selection = computed(() => chatSelection(hash.value))

  function updateHash() {
    hash.value = window.location.hash
  }

  watchEffect(() => {
    const requested = hash.value
    const next = activeView.value.key === 'chat' ? chatHref(selection.value) : '#/' + activeView.value.key
    if (requested === '' || ((profile.value || embedded) && requested !== next)) {
      window.history.replaceState(window.history.state, '', next)
      hash.value = next
    }
  })

  onMounted(() => window.addEventListener('hashchange', updateHash))
  onUnmounted(() => window.removeEventListener('hashchange', updateHash))

  function clearChatSelection() {
    if (!selection.value.sessionKey) return
    window.history.replaceState(window.history.state, '', chatHref())
    updateHash()
  }

  return { views, activeView, selection, clearChatSelection }
}
