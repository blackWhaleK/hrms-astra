<script setup>
import { approvalLabel, toolLabel } from '../approvalStatus.js'
import { duration, spanStyle, traceTime } from '../traceTiming.js'

defineProps({
  waterfall: { type: Object, required: true },
  selectedSeq: { type: Number, default: null },
})
const emit = defineEmits(['select'])
const reasons = {
  completed: '已完成', parked: '审批挂起', cancelled: '已取消',
  'step-budget': '步骤预算耗尽', 'model-failed': '模型失败',
}
function reason({ endReason, run }) {
  if (Object.hasOwn(reasons, endReason)) return reasons[endReason]
  if (endReason) return endReason
  return run.active == null && run.last != null ? '已结束' : '进行中'
}

function hint(node) {
  if (node.kind === 'request') return node.request.messages?.compaction ? '上下文压缩' : '模型推理'
  if (node.kind === 'approval') return '人工审批等待'
  return node.effectMeasured ? '外部调用区间' : '调用至结果（扣除挂起）'
}
</script>

<template>
  <section class="surface trace-waterfall" aria-label="回合瀑布流">
    <h2>回合瀑布流</h2>
    <p v-if="!waterfall.turns.length" class="section-note">暂无回合。</p>
    <section v-for="turn in waterfall.turns" :key="turn.number" class="trace-turn">
      <header class="timeline-card-heading">
        <h3>回合 {{ turn.number }} · 场景 v{{ turn.revision }}</h3>
        <span class="section-note">{{ reason(turn) }}</span>
      </header>
      <p v-if="turn.fromRevision" class="trace-revision">场景配置 v{{ turn.fromRevision }} → v{{ turn.revision }}</p>
      <p class="section-note">
        {{ traceTime(turn.run.first) }} · 活跃 {{ duration(turn.run.elapsed) }}
        <span v-if="turn.paused || turn.pausedMs != null"> · 挂起 {{ turn.paused ? '等待恢复' : duration(turn.pausedMs) }}</span>
      </p>

      <section v-for="step in turn.steps" :key="step.number" class="trace-step">
        <header class="timeline-card-heading">
          <h4>步骤 {{ step.number }} · 场景 v{{ turn.revision }}</h4>
          <span class="section-note">{{ reason(step) }} · {{ duration(step.run.elapsed) }}</span>
        </header>
        <ul v-if="step.nodes.length" class="trace-nodes">
          <li v-for="node in step.nodes" :key="node.seq" :data-kind="node.kind">
            <div class="trace-node-label">
              <button
                v-if="node.kind === 'request'" type="button" class="trace-request-link"
                :aria-pressed="node.seq === selectedSeq" @click="emit('select', node.seq)"
              >{{ hint(node) }} #{{ node.seq }}</button>
              <strong v-else>{{ toolLabel(node.toolName) }}</strong>
              <span v-if="node.kind === 'approval'" class="section-note">{{ approvalLabel(node.status) }}</span>
            </div>
            <span class="trace-node-metric section-note">
              <template v-if="node.kind !== 'request'">{{ hint(node) }} · </template>
              {{ duration(node.duration) }}
            </span>
            <div class="trace-track" aria-hidden="true">
              <span v-if="Number.isFinite(node.start)" :style="spanStyle(node.start, node.end, waterfall.axis)"></span>
            </div>
          </li>
        </ul>
      </section>
    </section>
  </section>
</template>
