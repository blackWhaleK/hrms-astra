<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { chartOptions } from '../chartOptions.js'
import { downloadBlob } from '../download.js'
import ViewTable from './ViewTable.vue'

const props = defineProps({ view: { type: Object, required: true } })
const isChart = computed(() => ['chart', 'raw_echarts'].includes(props.view.viewType))
const canvas = ref(null)
const ready = ref(false)
const failed = ref(false)
const downloadError = ref(false)
let chart
let observer

// 时间轴以不可变事件序号为键，同一快照的 SSE 重放无需重复初始化图表。
onMounted(async () => {
  if (!isChart.value) return
  try {
    const option = chartOptions(props.view)
    const { drawChart } = await import('../charts.js')
    if (!canvas.value) return
    chart = drawChart(canvas.value, option)
    observer = new ResizeObserver(() => chart.resize())
    observer.observe(canvas.value)
    ready.value = true
  } catch {
    failed.value = true
  }
})
onBeforeUnmount(() => {
  observer?.disconnect()
  chart?.dispose()
})

function download() {
  downloadError.value = false
  try {
    const url = chart.getDataURL({ type: 'png', pixelRatio: 2, backgroundColor: '#fff' })
    const bytes = Uint8Array.from(atob(url.split(',')[1]), char => char.charCodeAt(0))
    downloadBlob(new Blob([bytes], { type: 'image/png' }), props.view.title + '.png')
  } catch {
    downloadError.value = true
  }
}

function trend(item) {
  if (['up', 'down'].includes(item.trend)) return item.trend
  const delta = parseFloat(item.delta ?? item.change)
  if (delta < 0) return 'down'
  if (delta > 0) return 'up'
  return ''
}
</script>

<template>
  <article class="timeline-card ui-view">
    <header class="timeline-card-heading">
      <h3>{{ view.title }}</h3>
      <button v-if="isChart" type="button" class="secondary-button" :disabled="!ready" @click="download">下载 PNG</button>
    </header>
    <p v-if="view.subtitle" class="section-note">{{ view.subtitle }}</p>
    <p v-if="downloadError" role="alert" class="form-error">图表导出失败，请重试。</p>
    <p v-if="failed" role="alert" class="form-error">无法安全显示此图表。</p>
    <div v-else-if="isChart" ref="canvas" class="chart-canvas" role="img" :aria-label="view.title"></div>
    <ViewTable v-else-if="view.viewType === 'table'" :spec="view.spec" />
    <dl v-else-if="view.viewType === 'metrics'" class="metrics">
      <div v-for="(item, index) in view.spec.items" :key="index">
        <dt>{{ item.label }}</dt>
        <dd><strong>{{ item.value }}</strong> {{ item.unit }}</dd>
        <dd v-if="item.delta != null || item.change != null || item.status || item.trend" class="state-pill" :data-trend="trend(item)">
          {{ {up: '↑', down: '↓'}[trend(item)] }} {{ item.delta ?? item.change ?? item.status ?? item.trend }}
        </dd>
        <dd class="section-note">{{ item.description ?? item.note }}</dd>
      </div>
    </dl>
  </article>
</template>
