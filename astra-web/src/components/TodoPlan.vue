<script setup>
import { computed, ref, watch } from 'vue'
import AstraIcon from './AstraIcon.vue'

const props = defineProps({ plan: { type: Object, required: true }, runState: String })
const labels = { pending: '待处理', in_progress: '进行中', completed: '已完成', cancelled: '已取消' }
const done = computed(() => props.plan.todos.filter(item => item.status === 'completed').length)
const current = computed(() => props.plan.todos.find(item => item.status === 'in_progress'))
const expanded = ref(false)
watch(() => props.runState, state => {
  if (state === 'IDLE') expanded.value = false
})
</script>

<template>
  <section class="task-plan">
    <button type="button" :aria-expanded="expanded" @click="expanded = !expanded">
      <AstraIcon v-if="done === plan.todos.length" name="ok" :size="15" />
      <strong>已完成 {{ done }}/{{ plan.todos.length }}</strong>
      <progress :value="done" :max="plan.todos.length" aria-label="任务进度"></progress>
      <span aria-live="polite">{{ runState === 'IDLE' ? '本回合已结束' : current?.title || '任务进度' }}</span>
      <AstraIcon name="down" :size="14" />
    </button>
    <ol v-if="expanded">
      <li v-for="item in plan.todos" :key="item.id">
        <span :data-status="item.status">{{ labels[item.status] }}</span> {{ item.title }}
      </li>
    </ol>
  </section>
</template>
