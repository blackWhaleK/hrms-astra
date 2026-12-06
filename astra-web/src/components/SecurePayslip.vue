<script setup>
import { computed, onBeforeUnmount, onMounted, shallowRef } from 'vue'
import { createApi, sessionPath } from '../api.js'
import { secureDetailAccess } from '../secureDetails.js'

const props = defineProps({
  rlzyId: { type: String, required: true },
  sessionKey: { type: String, required: true },
  seq: { type: Number, required: true },
})

const state = shallowRef({ status: 'locked', details: null })
const api = createApi(props.rlzyId)
const path = sessionPath(props.sessionKey) + '/details/' + props.seq
const fields = [
  ['pay_month', '工资月份'],
  ['gross_pay', '应发工资'],
  ['deductions', '扣款'],
  ['net_pay', '实发工资'],
]
const visibleFields = computed(() => fields.flatMap(([key, label]) => {
  const value = state.value.details?.[key]
  return typeof value === 'string' || typeof value === 'number' ? [{ key, label, value }] : []
}))
const { clear, unlock } = secureDetailAccess(async signal => {
  const response = await api(path, { signal })
  if (response.seq !== props.seq || !response.uiDetails || typeof response.uiDetails !== 'object') {
    throw new Error('工资条响应无效')
  }
  return response.uiDetails
}, value => { state.value = value })

onMounted(() => window.addEventListener('pagehide', clear))
onBeforeUnmount(() => {
  window.removeEventListener('pagehide', clear)
  clear()
})
</script>

<template>
  <section class="timeline-card secure-card" aria-label="工资条安全卡">
    <div class="timeline-card-heading">
      <div>
        <h3>工资条</h3>
        <p v-if="state.status === 'locked'" class="section-note">已锁定，仅本人可解锁查看</p>
        <p v-if="state.status === 'loading'" class="section-note" role="status">正在解锁…</p>
      </div>
      <button
        v-if="state.status === 'open' || state.status === 'loading'"
        type="button" class="secondary-button" @click="clear"
      >{{ state.status === 'loading' ? '取消解锁' : '收起并清除' }}</button>
      <button v-else type="button" class="secondary-button" @click="unlock">解锁工资条</button>
    </div>
    <dl v-if="state.status === 'open' && visibleFields.length" class="payslip-fields">
      <div v-for="field in visibleFields" :key="field.key">
        <dt>{{ field.label }}</dt><dd>{{ field.value }}</dd>
      </div>
    </dl>
    <p v-else-if="state.status === 'open'" class="section-note">暂无工资条字段。</p>
    <p v-if="state.status === 'forbidden'" class="form-error" role="alert">当前身份无权查看此工资条。</p>
    <p v-if="state.status === 'error'" class="form-error" role="alert">解锁失败，请重试。</p>
  </section>
</template>
