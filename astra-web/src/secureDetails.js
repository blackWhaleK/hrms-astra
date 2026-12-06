export function secureDetailAccess(read, onChange) {
  let request

  function clear() {
    request?.abort()
    request = undefined
    onChange({ status: 'locked', details: null })
  }

  async function unlock() {
    if (request) return
    const active = new AbortController()
    request = active
    onChange({ status: 'loading', details: null })
    try {
      const details = await read(active.signal)
      if (request === active) onChange({ status: 'open', details })
    } catch (error) {
      if (request === active) {
        const status = error.status === 401 || error.status === 403 ? 'forbidden' : 'error'
        onChange({ status, details: null })
      }
    } finally {
      if (request === active) request = undefined
    }
  }

  return { clear, unlock }
}
