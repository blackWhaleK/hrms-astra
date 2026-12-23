<script setup>
import { ref, watchEffect } from 'vue'
import AstraIcon from './AstraIcon.vue'
import SessionList from './SessionList.vue'

const props = defineProps({ history: Object, tracing: Boolean, current: String })
const dialog = ref()
const query = ref('')
const opened = ref(false)

function open() {
  query.value = ''
  opened.value = true
  dialog.value.showModal()
}
// 搜索时逐页补齐更早的本人会话，关闭或清空关键词即停止继续翻页。
watchEffect(() => {
  const { more, loading, failed, load } = props.history
  if (opened.value && query.value.trim() && more.value && !loading.value && !failed.value) load()
})
defineExpose({ open })
</script>

<template>
  <dialog ref="dialog" class="search-dialog" aria-label="搜索会话" @close="opened = false">
    <header class="timeline-card-heading">
      <h2>搜索会话</h2>
      <button class="icon-button" aria-label="关闭搜索" @click="dialog.close()"><AstraIcon name="close" /></button>
    </header>
    <input v-model="query" type="search" placeholder="输入标题关键词" aria-label="搜索会话" autofocus>
    <SessionList v-if="opened" :tracing="tracing" :history="history" :query="query" :current="current" @navigate="dialog.close()" />
  </dialog>
</template>
