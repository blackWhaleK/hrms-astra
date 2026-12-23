<script setup>
import TraceSession from './TraceSession.vue'

defineProps({ rlzyId: String, sessionKey: String, summary: Object, agentNames: Map })
defineEmits(['loaded', 'search'])
</script>

<template>
  <section class="trace-page" aria-label="执行轨迹">
    <TraceSession v-if="sessionKey" :key="sessionKey" :session-key="sessionKey" :rlzy-id="rlzyId"
                  :summary="summary" :agent-names="agentNames" @loaded="$emit('loaded', $event)" />
    <div v-else class="trace-empty">
      <p>从侧栏“最近会话”选择会话，或搜索会话查看执行轨迹。</p>
      <button class="secondary-button" @click="$emit('search')">搜索会话</button>
    </div>
  </section>
</template>
