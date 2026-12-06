<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { createApi, sessionPath } from '../api.js'
import { chatHref } from '../sessionRoutes.js'
import { traceFault, verifiedTrace } from '../traceIntegrity.js'
import { timestamp, traceTime } from '../traceTiming.js'
import { requestMessages, traceWaterfall } from '../traceWaterfall.js'
import TraceInspector from './TraceInspector.vue'
import TraceWaterfall from './TraceWaterfall.vue'

const props = defineProps({
  rlzyId: { type: String, required: true },
  sessionKey: { type: String, required: true },
  title: { type: String, default: '会话 Trace' },
})
const api = createApi(props.rlzyId)
const controller = new AbortController()
const trace = shallowRef(null)
const fault = shallowRef(null)
const loading = ref(false)
const error = ref('')
const selectedSeq = ref(null)
const chainOpen = ref(false)
const waterfall = computed(() => traceWaterfall(trace.value))
const selected = computed(() => waterfall.value.requests.find(node => node.seq === selectedSeq.value))
const messages = computed(() => selected.value ? requestMessages(waterfall.value.messages, selected.value) : [])

async function load() {
  if (loading.value) return
  loading.value = true
  error.value = ''
  trace.value = null
  fault.value = null
  selectedSeq.value = null
  chainOpen.value = false
  try {
    const value = await api(sessionPath(props.sessionKey) + '/trace', { signal: controller.signal })
    if (controller.signal.aborted) return
    fault.value = traceFault(value)
    if (fault.value) return
    trace.value = verifiedTrace(value, props.sessionKey)
    if (!trace.value) throw new Error('Trace 响应无效')
    selectedSeq.value = waterfall.value.requests.at(-1)?.seq ?? null
  } catch (failure) {
    if (controller.signal.aborted) return
    fault.value = traceFault(failure)
    if (!fault.value) {
      error.value = failure.status === 403 ? '当前身份无权查看该会话。' : 'Trace 加载失败，请重试。'
    }
  } finally {
    loading.value = false
  }
}

onMounted(load)
onBeforeUnmount(() => controller.abort())
</script>

<template>
  <div class="trace-session">
    <p v-if="loading" class="surface empty" role="status">正在校验账本与内容快照…</p>
    <section v-else-if="fault" class="surface trace-fault" role="alert">
      <h2>完整性校验失败</h2>
      <p>账本哈希链或请求内容快照无法验证，瀑布流、单步检视与 Diff 已锁定。</p>
      <p v-if="fault.faultSeq">故障事件序号 #{{ fault.faultSeq }}</p>
      <button type="button" class="secondary-button" @click="load">重新校验</button>
    </section>
    <section v-else-if="error" class="surface empty">
      <p class="form-error" role="alert">{{ error }}</p>
      <button type="button" class="secondary-button" @click="load">重试</button>
    </section>
    <template v-else-if="trace">
      <header class="surface trace-head">
        <div class="timeline-card-heading">
          <h2>{{ title }}</h2>
          <span class="state-pill trace-verified" role="status">完整性已验证</span>
        </div>
        <p class="section-note">链头 #{{ trace.head.seq }}</p>
        <code>{{ trace.head.digest }}</code>
        <nav class="inline-controls" aria-label="会话操作">
          <a class="context-link" :href="chatHref({ sessionKey })">返回对话</a>
          <button type="button" class="secondary-button" @click="load">刷新 Trace</button>
        </nav>
      </header>
      <div class="trace-columns">
        <TraceWaterfall :waterfall="waterfall" :selected-seq="selectedSeq" @select="selectedSeq = $event" />
        <TraceInspector v-if="selected" :node="selected" :messages="messages" :requests="waterfall.requests" />
        <p v-else class="surface empty">当前会话尚无可检视的推理。</p>
      </div>
      <details class="surface trace-chain" @toggle="chainOpen = $event.target.open">
        <summary>账本事件链（{{ trace.entries.length }}）</summary>
        <ul v-if="chainOpen">
          <li v-for="{ event } in trace.entries" :key="event.seq">
            <span>#{{ event.seq }} · {{ event.type }} · {{ traceTime(timestamp(event.at)) }}</span>
            <code>{{ event.integrity.digest }}</code>
            <span v-if="event.integrity.previousDigest" class="section-note">
              前序摘要 <code>{{ event.integrity.previousDigest }}</code>
            </span>
          </li>
        </ul>
      </details>
    </template>
  </div>
</template>
