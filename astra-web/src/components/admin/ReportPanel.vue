<script setup>
import { computed, onMounted, ref } from 'vue'
import { adminPath, formatTime, queryPath } from '../../admin.js'
import { useAdminAction } from '../../composables/useAdminAction.js'

const props = defineProps({ api: { type: Function, required: true }, type: { type: String, required: true } })
const PAGE_SIZE = 30
const usage = props.type === 'usage'
const resourceLabels = { agent: '场景', mcp_scene: 'MCP 场景暴露' }
const filters = ref(usage ? { from: '', to: '', deptId: '', agentId: '', model: '' } : { targetType: '' })
const activeFilters = ref({ ...filters.value })
const rows = ref([])
const page = ref(0)
const auditCursors = ref([null])
const next = ref(false)
const summary = computed(() => rows.value.reduce((totals, row) => ({
  turnCount: totals.turnCount + row.turnCount,
  inputTokens: totals.inputTokens + row.inputTokens,
  outputTokens: totals.outputTokens + row.outputTokens,
}), { turnCount: 0, inputTokens: 0, outputTokens: 0 }))
const count = new Intl.NumberFormat('zh-CN')
const { busy, error, run } = useAdminAction()

async function load(target) {
  const pagination = usage ? { offset: target * PAGE_SIZE } : { beforeId: auditCursors.value[target] }
  const params = { ...activeFilters.value, ...pagination, limit: PAGE_SIZE + 1 }
  const result = await props.api(queryPath(adminPath(props.type), params))
  rows.value = result.slice(0, PAGE_SIZE)
  page.value = target
  next.value = result.length > PAGE_SIZE
  if (next.value && !usage) auditCursors.value[target + 1] = rows.value.at(-1).id
}

function apply() {
  activeFilters.value = { ...filters.value }
  auditCursors.value = [null]
  run(() => load(0))
}

onMounted(apply)
</script>

<template>
  <section class="admin-card surface">
    <header class="admin-heading"><h2>{{ usage ? '部门用量' : '管理审计' }}</h2>
      <span v-if="usage" class="section-note">按上海业务日</span></header>
    <form class="admin-inline admin-filters" @submit.prevent="apply">
      <template v-if="usage">
        <label>起始日期<input v-model="filters.from" type="date" /></label>
        <label>结束日期<input v-model="filters.to" type="date" /></label>
        <label>部门标识<input v-model.trim="filters.deptId" maxlength="64" /></label>
        <label>场景标识<input v-model.trim="filters.agentId" maxlength="64" /></label>
        <label>模型<input v-model.trim="filters.model" maxlength="128" /></label>
      </template>
      <label v-else>资源类型<select v-model="filters.targetType">
        <option value="">全部</option><option value="agent">场景</option><option value="plugin">代码插件</option>
        <option value="declarative_tool">HTTP 工具</option><option value="skill">Skill</option><option value="policy_document">制度</option>
        <option value="approval_group">审批组</option><option value="approval_rule">审批规则</option>
        <option value="mcp_scene">MCP 场景暴露</option>
        <option value="unknown_outcome">人工对账</option>
      </select></label>
      <button class="secondary-button" :disabled="busy" type="submit">查询</button>
    </form>
    <p v-if="error" class="form-error" role="alert">{{ error }}</p>
    <p v-if="!busy && !rows.length" class="section-note">没有符合条件的记录。</p>
    <template v-if="rows.length">
      <dl v-if="usage" class="admin-stats" aria-label="本页合计">
        <div><dt>本页回合</dt><dd>{{ count.format(summary.turnCount) }}</dd></div>
        <div><dt>输入 Token</dt><dd>{{ count.format(summary.inputTokens) }}</dd></div>
        <div><dt>输出 Token</dt><dd>{{ count.format(summary.outputTokens) }}</dd></div>
      </dl>
      <div class="admin-table-scroll">
        <table v-if="usage">
          <thead><tr><th scope="col">日期</th><th scope="col">部门</th><th scope="col">场景</th><th scope="col">模型</th>
            <th scope="col">回合</th><th scope="col">输入</th><th scope="col">输出</th></tr></thead>
          <tbody><tr v-for="row in rows" :key="[row.statDate, row.deptId, row.agentId, row.model].join('/')">
            <td>{{ row.statDate }}</td><td>{{ row.deptId }}</td><td>{{ row.agentId }}</td><td>{{ row.model }}</td>
            <td>{{ count.format(row.turnCount) }}</td><td>{{ count.format(row.inputTokens) }}</td><td>{{ count.format(row.outputTokens) }}</td>
          </tr></tbody>
        </table>
        <table v-else>
          <thead><tr><th scope="col">时间</th><th scope="col">操作人</th><th scope="col">动作</th><th scope="col">资源</th><th scope="col">详情</th></tr></thead>
          <tbody><tr v-for="row in rows" :key="row.id">
            <td>{{ formatTime(row.createdAt) }}</td><td>{{ row.rlzy_id }}</td><td>{{ row.action }}</td>
            <td>{{ resourceLabels[row.targetType] ?? row.targetType }}<br /><small>{{ row.targetId }}</small></td>
            <td><dl v-if="Object.keys(row.detail).length" class="admin-pairs">
              <template v-for="(value, key) in row.detail" :key="key"><dt>{{ key === 'agentId' ? '场景标识' : key }}</dt><dd>{{ value }}</dd></template>
            </dl><span v-else>—</span></td>
          </tr></tbody>
        </table>
      </div>
    </template>
    <nav v-if="page || next" class="admin-inline" aria-label="报表分页">
      <button type="button" class="secondary-button" :disabled="busy || page === 0" @click="run(() => load(page - 1))">上一页</button>
      <button type="button" class="secondary-button" :disabled="busy || !next" @click="run(() => load(page + 1))">下一页</button>
    </nav>
  </section>
</template>
