<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { createApi, sessionPath } from '../api.js'
import { traceFault, verifiedTrace } from '../traceIntegrity.js'
import { traceWaterfall } from '../traceWaterfall.js'
import TraceWaterfall from './TraceWaterfall.vue'

const props = defineProps({ rlzyId: String, sessionKey: String, summary: Object, agentNames: Map })
const emit = defineEmits(['loaded'])
const api = createApi(props.rlzyId)
const path = sessionPath(props.sessionKey)
const controller = new AbortController()
const { signal } = controller
const trace = shallowRef(null)
const fault = shallowRef(null)
const loading = ref(false)
const error = ref('')
const waterfall = computed(() => traceWaterfall(trace.value))
const scene = computed(() => {
  const id = props.summary?.agentId ?? waterfall.value.requests[0]?.request.agentId
  return props.agentNames?.get(id) ?? id ?? '场景'
})

async function load() {
  if (loading.value) return
  // 先卸载整个检视区（包括已打开的抽屉），重验期间也不允许读取旧快照。
  loading.value = true
  error.value = ''
  trace.value = null
  fault.value = null
  try {
    const value = await api(path + '/trace', { signal })
    if (signal.aborted) return
    const verified = verifiedTrace(value, props.sessionKey)
    if (!verified) {
      fault.value = traceFault(value) ?? { faultSeq: null }
      return
    }
    // MCP 会话及不在最近一页的深链也能通过本人详情取得 loopId。
    if (!props.summary) {
      const session = await api(path, { signal })
      if (signal.aborted) return
      if (session.sessionKey !== props.sessionKey) throw new Error('会话响应无效')
      emit('loaded', session)
    }
    trace.value = verified
  } catch (failure) {
    if (signal.aborted) return
    fault.value = traceFault(failure)
    if (!fault.value) {
      error.value = failure.status === 403 ? '当前身份无权查看该会话。' : '轨迹加载失败，请重试。'
    }
  } finally {
    loading.value = false
  }
}

onMounted(load)
onBeforeUnmount(() => controller.abort())
</script>

<template>
  <p v-if="loading" class="empty" role="status">正在校验账本与内容快照…</p>
  <section v-else-if="fault" class="surface trace-fault" role="alert">
    <h2>完整性校验失败</h2>
    <p>账本哈希链或请求内容快照无法验证，时间轴、事件列表与单步检视已锁定。</p>
    <p v-if="fault.faultSeq">故障事件序号 #{{ fault.faultSeq }}</p>
    <p v-else>未返回故障事件序号。</p>
    <button type="button" class="secondary-button" @click="load">重新校验</button>
  </section>
  <section v-else-if="error" class="empty">
    <p class="form-error" role="alert">{{ error }}</p>
    <button type="button" class="secondary-button" @click="load">重试</button>
  </section>
  <TraceWaterfall v-else-if="trace" :trace="trace" :waterfall="waterfall" :scene="scene"
                  :loop-id="summary?.loopId" @refresh="load" />
</template>
