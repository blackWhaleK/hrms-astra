// 保留浏览器处理下载所需的短暂窗口，即使点击异常也回收临时节点与 URL。
export function downloadBlob(blob, name) {
  const link = document.createElement('a')
  const url = URL.createObjectURL(blob)
  try {
    link.href = url
    link.download = name
    document.body.appendChild(link)
    link.click()
  } finally {
    link.remove()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
}
