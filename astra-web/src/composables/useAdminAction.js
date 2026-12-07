import { ref } from 'vue'
import { adminError } from '../admin.js'

export function useAdminAction() {
  const busy = ref(false)
  const error = ref('')
  const notice = ref('')

  async function run(action, message = '') {
    if (busy.value) return
    busy.value = true
    error.value = ''
    notice.value = ''
    try {
      await action()
      notice.value = message
    } catch (failure) {
      if (failure.name !== 'AbortError') error.value = adminError(failure)
    } finally {
      busy.value = false
    }
  }

  return { busy, error, notice, run }
}
