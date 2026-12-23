<script setup>
import { computed } from 'vue'
import { chatHref, traceHref } from '../sessionRoutes.js'

const props = defineProps({ history: Object, tracing: Boolean, current: String, query: String })
defineEmits(['navigate'])
const { sessions, loading, more, failed, load } = props.history
const matches = computed(() => {
  const term = props.query?.trim().toLowerCase()
  return term ? sessions.value.filter(item => item.title.toLowerCase().includes(term)) : sessions.value
})
const date = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric' })
</script>

<template>
  <div class="session-list">
    <a v-for="item in matches" :key="item.sessionKey" :href="tracing ? traceHref(item.sessionKey) : chatHref(item)" :title="item.title"
       :aria-current="item.sessionKey === current ? 'page' : undefined" @click="$emit('navigate')">
      <span class="truncate">{{ item.title }}</span>
      <small v-if="item.lastActivityAt">{{ date.format(new Date(item.lastActivityAt)) }}</small>
    </a>
    <small v-if="!matches.length && !loading && !failed">{{ query ? '暂无匹配会话' : '暂无会话' }}</small>
    <small v-if="loading" role="status">正在加载会话…</small>
    <button v-else-if="more" type="button" @click="load">{{ failed ? '加载失败，重试' : '加载更多' }}</button>
  </div>
</template>
