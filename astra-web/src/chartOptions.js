// 与 ViewValidator 同步。即使历史快照来自旧版本，也只把允许的纯数据交给画布。
const roots = new Set(('title legend grid tooltip xAxis yAxis radar series color visualMap ' +
  'backgroundColor animation polar radiusAxis angleAxis').split(' '))
const fields = new Set(('name type text subtext left top right bottom width height data value show color ' +
  'backgroundColor borderColor borderWidth borderRadius opacity fontSize fontWeight textStyle itemStyle ' +
  'lineStyle areaStyle radius center label labelLine position distance rotate axisLabel axisLine axisTick ' +
  'splitLine splitNumber interval min max orient stack smooth symbolSize barWidth trigger containLabel inverse ' +
  'boundaryGap xAxisIndex yAxisIndex indicator shape inRange calculable pieces dimension range categories ' +
  'sort gap minSize maxSize emphasis focus scale startAngle endAngle children silent selectedMode coordinateSystem').split(' '))
const seriesTypes = new Set(('bar line pie radar scatter effectScatter funnel heatmap gauge boxplot candlestick treemap sunburst').split(' '))
const unsafe = /<[a-z!\/]|\\|(?:https?|image|javascript|data|file|ftp|blob)\s*:|\/\/|function\s*\(|=>|url\s*\(/i
const MAX_DEPTH = 12

function clean(value, depth = 0) {
  if (depth > MAX_DEPTH) throw new Error('图表层级过深')
  if (typeof value === 'string' && !unsafe.test(value)) return value
  if (value === null || typeof value === 'boolean' || Number.isFinite(value)) return value
  if (Array.isArray(value)) return value.map(item => clean(item, depth + 1))
  if (typeof value !== 'object') throw new Error('图表含不支持的数据')
  const result = {}
  const allowed = depth ? fields : roots
  for (const [key, child] of Object.entries(value)) {
    if (allowed.has(key)) result[key] = clean(child, depth + 1)
  }
  return result
}

function structured({ type, categories, series }) {
  const common = { legend: { type: 'scroll', bottom: 0 } }
  if (type === 'pie' || type === 'donut') {
    const step = (type === 'pie' ? 70 : 50) / series.length
    return { ...common, series: series.map(({ name, data }, i) => ({
      type: 'pie', name, radius: [(70 - step * (i + 1)) + '%', (70 - step * i) + '%'],
      label: { show: i === 0 }, data: data.map((value, index) => ({ name: categories[index], value })),
    })) }
  }
  if (type === 'radar') {
    return {
      ...common, radar: { radius: '60%', indicator: categories.map(name => ({ name })) },
      series: [{ type, data: series.map(({ name, data }) => ({ name, value: data })) }],
    }
  }
  const horizontal = type === 'horizontal_bar'
  const mixed = type === 'dual_axis' || type === 'combo'
  const dual = type === 'dual_axis' || (mixed && series.some(item => item.yAxisIndex === 1))
  const category = { type: 'category', data: categories }
  const value = { type: 'value' }
  const yAxis = dual ? [value, { type: 'value', splitLine: { show: false } }] : value
  return {
    ...common, tooltip: { trigger: 'axis' }, grid: { top: 28, bottom: 55, left: 14, right: 16, containLabel: true },
    xAxis: horizontal ? value : category, yAxis: horizontal ? category : yAxis,
    series: series.map((item, i) => {
      let kind = ['line', 'area'].includes(type) ? 'line' : 'bar'
      if (mixed) kind = item.type ?? (i ? 'line' : 'bar')
      const result = { name: item.name, data: item.data, type: kind }
      if (dual) result.yAxisIndex = item.yAxisIndex ?? (kind === 'line' ? 1 : 0)
      if (type === 'area') result.areaStyle = {}
      if (type === 'stacked_bar') result.stack = 'total'
      return result
    }),
  }
}

export function chartOptions({ viewType, spec, title, subtitle }) {
  if ([title, subtitle].some(value => typeof value === 'string' && unsafe.test(value))) {
    throw new Error('图表标题含不支持的数据')
  }
  const source = viewType === 'chart' ? structured(spec) : spec.option ?? spec
  const option = clean(source)
  if (!Array.isArray(option.series) || !option.series.length || option.series.length > 20 ||
      option.series.some(item => !seriesTypes.has(item.type) || !Array.isArray(item.data) || item.data.length > 500)) {
    throw new Error('不支持的图表系列')
  }
  option.tooltip = { ...option.tooltip, renderMode: 'richText', confine: true }
  option.animation = false
  return option
}
