<script setup>
import { computed, nextTick, ref, shallowRef, watch } from 'vue'
import { duration } from '../traceTiming.js'
import { filterRounds, traceRoles, traceRows } from '../traceRows.js'
import { requestMessages } from '../traceWaterfall.js'
import AstraIcon from './AstraIcon.vue'
import TraceRunDetails from './TraceRunDetails.vue'
import TraceInspector from './TraceInspector.vue'
import TraceLanes from './TraceLanes.vue'

const props = defineProps({ waterfall: Object, trace: Object, scene: String, loopId: String })
defineEmits(['refresh'])
const expanded = ref(false)
const lanesOpen = ref(true)
const role = ref('all')
const query = ref('')
const selected = shallowRef(null)
const collapsed = ref(new Set())
const headers = new Map()
const rounds = computed(() => traceRows(props.waterfall.turns, props.scene))
const visible = computed(() => filterRounds(rounds.value, role.value, query.value))
const counts = computed(() => {
  const result = { all: 0, user: 0, assistant: 0, context: 0, tool: 0 }
  for (const { rows } of rounds.value) {
    result.all += rows.length
    for (const row of rows) result[row.role]++
  }
  return result
})
const messages = computed(() => selected.value?.request ? requestMessages(props.waterfall.messages, selected.value) : [])
watch([role, query], () => collapsed.value.clear())

function reset() {
  role.value = 'all'
  query.value = ''
}

function toggle(number) {
  if (!collapsed.value.delete(number)) collapsed.value.add(number)
}

async function jump(number) {
  reset()
  collapsed.value.delete(number)
  await nextTick()
  const header = headers.get(number)
  header?.focus({ preventScroll: true })
  header?.scrollIntoView({ behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth', block: 'start' })
}
</script>

<template>
  <header class="trace-summary">
    <div class="inline-controls trace-stats">
      <button class="trace-mode" :aria-expanded="expanded" @click="expanded = !expanded">
        <AstraIcon name="down" :size="15" />运行模式
      </button>
      <span title="扣除轮间空闲及挂起等待">活跃时长 <b>{{ duration(waterfall.activeAxis.end) }}</b></span>
      <span>轮次 <b>{{ rounds.length }}</b></span>
      <span>模型调用 <b>{{ waterfall.requests.length }}</b></span>
      <label class="trace-search">
        <AstraIcon name="search" :size="16" />
        <input v-model="query" type="search" aria-label="搜索轨迹" placeholder="搜索轨迹">
      </label>
      <button class="icon-button trace-fold" :aria-expanded="lanesOpen" aria-label="展开或收起时间轴"
              @click="lanesOpen = !lanesOpen"><AstraIcon name="down" :size="16" /></button>
    </div>
    <TraceRunDetails v-if="expanded" :rounds="rounds" :scene="scene" :loop-id="loopId" :trace="trace" @refresh="$emit('refresh')" />
    <div class="inline-controls trace-filters" role="group" aria-label="轨迹分类">
      <button v-for="(label, key) in traceRoles" :key="key" :data-role="key" :aria-pressed="role === key" @click="role = key">
        {{ label }} <small>{{ counts[key] }}</small>
      </button>
    </div>
  </header>
  <TraceLanes v-if="lanesOpen" :rounds="rounds" :axis="waterfall.activeAxis" @jump="jump" @select="selected = $event" />
  <section v-for="{ turn, title, rows, label } in visible" :key="turn.number" class="trace-round">
    <button :ref="el => headers.set(turn.number, el)" class="trace-heading" :aria-expanded="!collapsed.has(turn.number)"
            @click="toggle(turn.number)">
      <AstraIcon name="down" :size="15" /><b>第 {{ turn.number }} 轮</b>
      <span class="truncate" :title="title">{{ title ? '「' + title + '」' : label }}</span>
      <small>{{ rows.length }} 条 · 活跃 {{ duration(turn.run.elapsed) }}
        <template v-if="turn.pausedMs != null"> · 挂起等待 {{ duration(turn.pausedMs) }}</template>
        <template v-if="turn.paused"> · 挂起等待中</template>
        <template v-else-if="turn.run.active != null"> · 进行中</template>
        <template v-else-if="turn.endReason && turn.endReason !== 'completed'"> · {{ turn.endReason }}</template>
      </small>
    </button>
    <template v-if="!collapsed.has(turn.number)">
      <button v-for="row in rows" :key="row.seq" class="trace-event" :data-role="row.role" @click="selected = row">
        <small>{{ row.step ? '第 ' + row.step + ' 步' : '' }}</small>
        <span class="trace-role">{{ traceRoles[row.role] }}</span>
        <span class="truncate">{{ row.text }}</span>
        <small v-if="row.duration != null" class="trace-elapsed">
          <AstraIcon name="ok" :size="15" />{{ row.kind === 'approval' ? '等待 ' : '' }}{{ duration(row.duration) }}
        </small>
      </button>
    </template>
  </section>
  <div v-if="!visible.length" class="trace-empty">
    <template v-if="rounds.length">没有匹配的轨迹记录。<button class="secondary-button" @click="reset">清空筛选</button></template>
    <p v-else>当前会话尚无回合。</p>
  </div>
  <TraceInspector v-if="selected" :node="selected" :messages="messages" :requests="waterfall.requests"
                  :scene="scene" @close="selected = null" />
</template>
