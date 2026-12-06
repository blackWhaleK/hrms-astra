<script setup>
import { watch } from 'vue'
import ApprovalQueueItem from './ApprovalQueueItem.vue'
import { useApprovalQueue } from '../composables/useApprovalQueue.js'

const props = defineProps({
  rlzyId: { type: String, required: true },
  pendingApprovals: { type: Number, required: true },
  streamStatus: { type: String, required: true },
})
const emit = defineEmits(['changed'])
const { queue, items, page, hasNext, loading, answering, loadError, actionError, feedback, refresh, choose, showPage, answer } =
  useApprovalQueue(props.rlzyId, () => emit('changed'))

watch([() => props.pendingApprovals, () => props.streamStatus], ([count, status], [previousCount, previousStatus]) => {
  if ((status === 'connected' && previousStatus !== status) || count !== previousCount) refresh()
})
</script>

<template>
  <section class="approvals-page" aria-label="审批队列">
    <div class="approval-toolbar">
      <div class="approval-filters" role="group" aria-label="按审批状态筛选">
        <button type="button" :aria-pressed="queue === 'PENDING'" :disabled="Boolean(answering)" @click="choose('PENDING')">
          待办<span v-if="pendingApprovals > 0"> {{ pendingApprovals }}</span>
        </button>
        <button
          type="button" :aria-pressed="queue === 'COMPLETED'" :disabled="Boolean(answering)" @click="choose('COMPLETED')"
        >已办</button>
      </div>
      <button type="button" class="secondary-button" :disabled="loading || Boolean(answering)" @click="refresh">
        刷新
      </button>
    </div>
    <p v-if="feedback" class="section-note" role="status">{{ feedback }}</p>
    <p v-if="actionError" class="form-error" role="alert">{{ actionError }}</p>
    <p v-if="loadError" class="form-error" role="alert">{{ loadError }}</p>
    <p v-if="loading && !items.length" class="surface empty" role="status">正在加载审批…</p>
    <p v-else-if="!loadError && !items.length" class="surface empty">{{ queue === 'PENDING' ? '暂无待办审批。' : '暂无已办审批。' }}</p>
    <ApprovalQueueItem
      v-for="item in items" :key="item.decisionId" :item="item" :pending="queue === 'PENDING'"
      :disabled="loading || Boolean(answering)" :submitting="answering === item.decisionId"
      @answer="(approved, reason) => answer(item, approved, reason)"
    />
    <nav v-if="page > 0 || hasNext" class="inline-controls" aria-label="审批分页">
      <button type="button" class="secondary-button" :disabled="loading || Boolean(answering) || page === 0" @click="showPage(page - 1)">
        上一页
      </button>
      <button type="button" class="secondary-button" :disabled="loading || Boolean(answering) || !hasNext" @click="showPage(page + 1)">
        下一页
      </button>
    </nav>
  </section>
</template>
