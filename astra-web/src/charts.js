import { init, use } from 'echarts/core'
import {
  BarChart, LineChart, PieChart, ScatterChart, EffectScatterChart, RadarChart, FunnelChart,
  HeatmapChart, GaugeChart, BoxplotChart, CandlestickChart, TreemapChart, SunburstChart,
} from 'echarts/charts'
import {
  GridComponent, RadarComponent, TooltipComponent, LegendComponent, TitleComponent, VisualMapComponent, PolarComponent,
} from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'

use([
  BarChart, LineChart, PieChart, ScatterChart, EffectScatterChart, RadarChart, FunnelChart,
  HeatmapChart, GaugeChart, BoxplotChart, CandlestickChart, TreemapChart, SunburstChart,
  GridComponent, RadarComponent, TooltipComponent, LegendComponent, TitleComponent, VisualMapComponent, PolarComponent,
  CanvasRenderer,
])

export function drawChart(element, option) {
  const chart = init(element, null, { renderer: 'canvas' })
  try {
    chart.setOption(option)
    return chart
  } catch (error) {
    chart.dispose()
    throw error
  }
}
