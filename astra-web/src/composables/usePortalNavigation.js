import { computed, onMounted, onUnmounted, ref, watchEffect } from 'vue'
import { availableViews, resolveView } from '../portal.js'

export function usePortalNavigation(embedded, profile) {
  const hash = ref(window.location.hash)
  const views = computed(() => availableViews(embedded, profile.value?.roles))
  const activeView = computed(() => resolveView(hash.value, views.value))

  function updateHash() {
    hash.value = window.location.hash
  }

  watchEffect(() => {
    const requested = hash.value
    if (requested === '' || ((profile.value || embedded) && requested !== '#/' + activeView.value.key)) {
      const next = '#/' + activeView.value.key
      window.history.replaceState(window.history.state, '', next)
      hash.value = next
    }
  })

  onMounted(() => window.addEventListener('hashchange', updateHash))
  onUnmounted(() => window.removeEventListener('hashchange', updateHash))

  return { views, activeView }
}
