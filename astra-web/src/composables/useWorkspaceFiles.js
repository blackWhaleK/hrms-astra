import { downloadBlob } from '../download.js'
import { onBeforeUnmount, reactive, watch } from 'vue'
import { ApiError, createApi } from '../api.js'

export const MAX_ATTACHMENTS = 20
export const workspaceKey = Symbol('workspace')
export const fileName = path => path.split('/').at(-1)

export function fileSize(value) {
  let unit = 0
  while (value >= 1024 && unit < 3) {
    value /= 1024
    unit++
  }
  return Number(value.toFixed(2)) + ' ' + ['B', 'KB', 'MB', 'GB'][unit]
}

export function uploadFile(rlzyId, file, progress, signal) {
  return new Promise((resolve, reject) => {
    signal.throwIfAborted()
    const xhr = new XMLHttpRequest()
    const abort = () => xhr.abort()
    const body = new FormData()
    body.append('file', file)
    xhr.open('POST', '/api/v1/files')
    xhr.setRequestHeader('X-Rlzy-Id', rlzyId)
    xhr.responseType = 'json'
    xhr.upload.onprogress = event => {
      if (event.lengthComputable) progress(Math.round(100 * event.loaded / event.total))
    }
    xhr.onload = () => {
      if (xhr.status === 201 && xhr.response?.path) resolve(xhr.response)
      else reject(new ApiError(xhr.status, xhr.response?.code))
    }
    xhr.onerror = xhr.onabort = () => reject(new ApiError(xhr.status))
    xhr.onloadend = () => signal.removeEventListener('abort', abort)
    signal.addEventListener('abort', abort)
    xhr.send(body)
  })
}

function initial() {
  return { picking: false, selected: [], open: false, directory: '', listing: null, path: '', page: null, history: [], busy: false, error: '' }
}

export function useWorkspaceFiles(profile) {
  const state = reactive(initial())
  let accept
  let pending
  let api

  function close() {
    pending?.abort()
    accept = undefined
    Object.assign(state, initial())
  }

  // 切换身份、目录或预览页时取消原请求，迟到的旧正文也不能覆盖当前抽屉。
  watch(profile, current => {
    close()
    api = createApi(current?.rlzy_id)
  }, { immediate: true, flush: 'sync' })
  onBeforeUnmount(close)

  async function load(request, apply) {
    pending?.abort()
    pending = new AbortController()
    const { signal } = pending
    Object.assign(state, { open: true, busy: true, error: '' })
    try {
      const data = await request(signal)
      if (!signal.aborted) apply(data)
    } catch {
      if (!signal.aborted) state.error = '操作失败，请检查文件是否存在或格式是否受支持。'
    } finally {
      if (!signal.aborted) state.busy = false
    }
  }

  function browse(directory = '') {
    Object.assign(state, { directory, listing: null, path: '', page: null, history: [] })
    return load(signal => api('/files?' + new URLSearchParams({ dir: directory }), { signal }),
      listing => { state.listing = listing })
  }

  function pick(selected, callback) {
    state.selected = selected.map(file => file.path)
    state.picking = true
    accept = callback
    return browse()
  }

  function choose(item) {
    if (!state.picking || item.kind !== 'file' || state.selected.includes(item.path)) return
    accept({ path: item.path, fileName: fileName(item.path) })
    close()
  }

  function preview(path, sheet = '', offsets = []) {
    const offset = offsets.at(-1) ?? 1
    const query = new URLSearchParams({ path, offset, limit: /\.pdf$/i.test(path) ? 1 : 100 })
    if (/\.csv$/i.test(path)) query.set('sheet', 'CSV')
    else if (sheet) query.set('sheet', sheet)
    if (state.path !== path) Object.assign(state, { path, page: null, history: [] })
    return load(signal => api('/files/preview?' + query, { signal }), page => {
      state.page = page
      state.history = offsets
    })
  }

  function flip(forward) {
    // 后端还会按字节截页，上一页必须使用实际访问过的起点。
    const offsets = forward ? [...state.history, state.page.nextOffset] : state.history.slice(0, -1)
    return preview(state.path, state.page.sheet, offsets)
  }

  function remove(path) {
    return load(signal => api('/files?' + new URLSearchParams({ path }), { method: 'DELETE', signal }),
      () => browse(state.directory))
  }

  async function download(path) {
    const owner = profile.value
    try {
      const blob = await api('/files/content?' + new URLSearchParams({ path }), { binary: true })
      if (!owner || profile.value !== owner) return
      downloadBlob(blob, fileName(path))
    } catch {
      if (profile.value === owner) {
        state.open = true
        state.error = '下载失败，文件可能已删除或过期。'
      }
    }
  }

  return { state, close, browse, pick, choose, preview, flip, download, remove }
}
