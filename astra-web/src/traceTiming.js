const time = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit',
})

export function timestamp(value) {
  return value == null ? null : Date.parse(value)
}

export function elapsed(start, end) {
  return Number.isFinite(start) && Number.isFinite(end) && end >= start ? end - start : null
}

export function duration(value) {
  if (!Number.isFinite(value)) return '未记录'
  if (value === 0) return '< 1 ms'
  if (value < 1000) return value + ' ms'
  if (value < 60_000) return (value / 1000).toFixed(2) + ' 秒'
  const minutes = Math.floor(value / 60_000)
  const seconds = Math.floor(value / 1000) % 60
  if (minutes < 60) return minutes + ' 分 ' + seconds + ' 秒'
  return Math.floor(minutes / 60) + ' 小时 ' + minutes % 60 + ' 分'
}

export function traceTime(value) {
  return Number.isFinite(value) ? time.format(value) : '未记录'
}

export function spanStyle(start, end, axis) {
  if (!Number.isFinite(start) || !Number.isFinite(axis.start)) return {}
  const fraction = value => Math.min(100, Math.max(0, 100 * (value - axis.start) / Math.max(1, axis.end - axis.start)))
  const left = fraction(start)
  const width = Number.isFinite(end) ? Math.max(0, fraction(end) - left) : 0
  return { left: left + '%', width: width + '%' }
}
