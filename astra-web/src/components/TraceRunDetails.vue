<script setup>
import { ref } from 'vue'
import { timestamp, traceTime } from '../traceTiming.js'

defineProps({ trace: Object, rounds: Array, loopId: String, scene: String })
defineEmits(['refresh'])
const chainOpen = ref(false)
</script>

<template>
  <section class="trace-run">
    <div class="inline-controls">
      <strong>{{ loopId }} · {{ scene }}</strong>
      <span class="state-pill trace-verified" role="status">完整性已验证</span>
      <button class="secondary-button" @click="$emit('refresh')">刷新轨迹</button>
    </div>
    <p v-if="loopId === 'astra.mcp'">MCP 桥接会话，模型步骤由本地桥接器执行。</p>
    <p v-for="{ turn, label } in rounds" :key="turn.number">
      第 {{ turn.number }} 轮 · {{ label }} · {{ traceTime(turn.run.first) }}
    </p>
    <p>链头 #{{ trace.head.seq }} · SHA-256 <code>{{ trace.head.digest }}</code></p>
    <details class="trace-chain" @toggle="chainOpen = $event.target.open">
      <summary>账本事件链（{{ trace.entries.length }}）</summary>
      <ul v-if="chainOpen">
        <li v-for="{ event } in trace.entries" :key="event.seq">
          <strong>#{{ event.seq }} · {{ event.type }} · {{ traceTime(timestamp(event.at)) }}</strong>
          <code>digest · {{ event.integrity.digest }}</code>
          <code>previousDigest · {{ event.integrity.previousDigest ?? '链起点' }}</code>
        </li>
      </ul>
    </details>
  </section>
</template>
