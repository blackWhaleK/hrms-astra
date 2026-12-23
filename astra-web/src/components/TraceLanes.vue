<script setup>
import { computed } from 'vue'
import { activeSpan } from '../traceWaterfall.js'
import { duration, spanStyle } from '../traceTiming.js'

const props = defineProps({ rounds: Array, axis: Object })
defineEmits(['jump', 'select'])
const lanes = computed(() => {
  const bars = { request: [], tool: [] }
  for (const { turn, rows } of props.rounds) {
    for (const row of rows) {
      if (row.kind !== 'request' && row.kind !== 'tool') continue
      const { start, end } = activeSpan(turn, row)
      if (!Number.isFinite(start)) continue
      const title = '第 ' + row.turn + ' 轮 · 第 ' + row.step + ' 步 · ' +
        (row.toolName || '模型推理') + ' · ' + duration(row.duration)
      bars[row.kind].push({ row, title, style: spanStyle(start, end, props.axis) })
    }
  }
  return [{ label: '模型', bars: bars.request }, { label: '工具', bars: bars.tool }]
})
</script>

<template>
  <section class="trace-lanes" aria-label="执行时间轴">
    <div class="trace-lane">
      输入
      <div class="trace-track">
        <button v-for="{ turn } in rounds" :key="turn.number" class="trace-point"
                :style="{ left: spanStyle(turn.offset, null, axis).left }"
                :aria-label="'定位第 ' + turn.number + ' 轮输入'" :title="'第 ' + turn.number + ' 轮'"
                @click="$emit('jump', turn.number)"></button>
      </div>
    </div>
    <div v-for="lane in lanes" :key="lane.label" class="trace-lane">
      {{ lane.label }}
      <div class="trace-track">
        <button v-for="{ row, title, style } in lane.bars" :key="row.seq" class="trace-bar" :data-kind="row.kind"
                :style="style" :title="title" :aria-label="title" @click="$emit('select', row)"></button>
      </div>
    </div>
  </section>
</template>
