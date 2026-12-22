<script setup>
import { computed, ref, watch } from 'vue'
import { compareTraceRequests } from '../traceDiff.js'
import TraceDiffGroup from './TraceDiffGroup.vue'

const props = defineProps({
  node: { type: Object, required: true },
  requests: { type: Array, required: true },
})
const baselineSeq = ref('')
const candidates = computed(() => props.requests.filter(request => request.seq !== props.node.seq))
const baseline = computed(() => candidates.value.find(request => String(request.seq) === baselineSeq.value))
const comparison = computed(() => baseline.value
  ? compareTraceRequests(baseline.value.request, props.node.request) : null)

watch(() => props.node.seq, seq => {
  const previous = candidates.value.findLast(request => request.seq < seq)
  baselineSeq.value = previous ? String(previous.seq) : ''
}, { immediate: true })

function option(node) {
  return '#' + node.seq + ' · 回合 ' + node.turn + ' / 步骤 ' + node.step + ' · 场景 v' + node.request.agentRevision
}
</script>

<template>
  <div class="trace-inspector-list">
    <p v-if="!candidates.length" class="section-note">至少需要两次推理记录才能对比。</p>
    <template v-else>
      <label class="trace-compare-select">
        <span>对比基准</span>
        <select v-model="baselineSeq">
          <option value="">选择同会话的一次推理</option>
          <option v-for="candidate in candidates" :key="candidate.seq" :value="String(candidate.seq)">
            {{ option(candidate) }}
          </option>
        </select>
      </label>
      <div v-if="comparison" :key="baseline.seq + '-' + node.seq" class="trace-inspector-list">
        <p class="section-note">场景修订 · 基准 v{{ baseline.request.agentRevision }} → 当前 v{{ node.request.agentRevision }}</p>
        <h3>System Prompt 分段对比</h3>
        <p v-if="!comparison.prompts.length" class="section-note">没有可比较的提示词分段。</p>
        <TraceDiffGroup v-for="group in comparison.prompts" :key="group.id" :group="group" />
        <h3>工具 Schema 对比</h3>
        <p v-if="!comparison.tools.length" class="section-note">两次推理均未披露工具。</p>
        <TraceDiffGroup v-for="group in comparison.tools" :key="group.id" :group="group" />
      </div>
    </template>
  </div>
</template>
