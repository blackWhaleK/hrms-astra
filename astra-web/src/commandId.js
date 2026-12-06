export function newCommandId() {
  // getRandomValues 也允许通过内网 HTTP 入口使用。
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  return Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')
}
