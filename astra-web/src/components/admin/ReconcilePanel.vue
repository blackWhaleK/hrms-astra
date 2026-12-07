<script setup>
import { onMounted, ref } from 'vue'
import { adminPath, formatTime, queryPath } from '../../admin.js'
import { useAdminAction } from '../../composables/useAdminAction.js'

const props = defineProps({ api: { type: Function, required: true } })
const PAGE_SIZE = 20
const queue = ref('PENDING')
const rows = ref([])
const page = ref(0)
const hasNext = ref(false)
const current = ref('')
const reason = ref('')
const outcome = ref('')
const { busy, error, notice, run } = useAdminAction()
const path = adminPath('reconcile')
const outcomes = { APPROVED: '确认已落单', REJECTED: '确认未落单' }

async function load(next = page.value) {
  const items = await props.api(queryPath(path, {
    status: queue.value, limit: PAGE_SIZE + 1, offset: next * PAGE_SIZE,
  }))
  rows.value = items.slice(0, PAGE_SIZE)
  page.value = next
  hasNext.value = items.length > PAGE_SIZE
}

function select(item) {
  current.value = item.decisionId
  reason.value = ''
  outcome.value = ''
}

function changeQueue(value) {
  current.value = ''
  queue.value = value
  run(() => load(0))
}

function submit(item) {
  run(async () => {
    await props.api(adminPath('reconcile', item.decisionId), {
      method: 'POST', body: { expectedRevision: item.revision, outcome: outcome.value, reason: reason.value },
    })
    current.value = ''
    await load()
    if (!rows.value.length && page.value > 0) await load(page.value - 1)
  }, '对账结论已提交。')
}

onMounted(() => run(load))
</script>

<template>
  <section class="admin-card surface">
    <header class="admin-heading"><h2>未知结果人工对账</h2><button type="button" class="secondary-button" :disabled="busy" @click="run(load)">刷新</button></header>
    <div class="admin-inline">
      <button v-for="[value, label] in [['PENDING', '待对账'], ['COMPLETED', '已对账']]" :key="value"
              type="button" class="secondary-button" :aria-pressed="queue === value" :disabled="busy" @click="changeQueue(value)">{{ label }}</button>
    </div>
    <p v-if="error" class="form-error" role="alert">{{ error }}</p>
    <p v-if="notice" class="admin-notice" role="status">{{ notice }}</p>
    <p v-if="!busy && !rows.length" class="section-note">当前队列没有对账单。</p>
    <article v-for="item in rows" :key="item.decisionId" class="admin-entry">
      <header class="admin-heading">
        <div><h3>{{ item.toolName }}</h3>
          <p class="section-note">{{ item.requesterName }} · {{ item.requesterDeptName || '—' }} · {{ formatTime(item.createdAt) }}</p></div>
        <span class="admin-state">{{ queue === 'PENDING' ? '待核实' : (outcomes[item.status] || item.status) }}</span>
      </header>
      <p>{{ item.summary }}</p>
      <dl class="admin-pairs"><dt>原幂等键</dt><dd><code>{{ item.effectId }}</code></dd><dt>对账单</dt><dd>{{ item.decisionId }}</dd></dl>
      <template v-if="queue === 'PENDING'">
        <button v-if="current !== item.decisionId" class="secondary-button" type="button" :disabled="busy" @click="select(item)">填写对账结论</button>
        <form v-else class="admin-form" @submit.prevent="submit(item)">
          <label>核实结果<select v-model="outcome" required>
            <option value="" disabled>选择结论</option><option value="CONFIRMED_CREATED">确认已落单</option>
            <option value="CONFIRMED_NOT_CREATED">确认未落单</option>
          </select></label>
          <label>核实说明<textarea v-model.trim="reason" maxlength="512" required rows="3" /></label>
          <div class="admin-inline">
            <button class="primary-button" :disabled="busy" type="submit">提交结论</button>
            <button class="secondary-button" :disabled="busy" type="button" @click="current = ''">取消</button>
          </div>
        </form>
      </template>
      <p v-else-if="item.answeredByName" class="section-note">{{ item.answeredByName }} · {{ formatTime(item.answeredAt) }}</p>
    </article>
    <nav v-if="page || hasNext" class="admin-inline" aria-label="对账分页">
      <button type="button" class="secondary-button" :disabled="busy || page === 0" @click="run(() => load(page - 1))">上一页</button>
      <button type="button" class="secondary-button" :disabled="busy || !hasNext" @click="run(() => load(page + 1))">下一页</button>
    </nav>
  </section>
</template>
