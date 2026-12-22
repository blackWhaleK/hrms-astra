<script setup>
import { onMounted, ref } from 'vue'
import { formatTime } from '../../admin.js'
import { auditPath, outcomes, ownedChat, PAGE_SIZE } from '../../mcp.js'
import { useAdminAction } from '../../composables/useAdminAction.js'

const props = defineProps({ api: { type: Function, required: true }, rlzyId: { type: String, required: true } })
const { busy, error, run } = useAdminAction()
const filters = ref({ agentId: '', rlzyId: '', toolName: '', outcome: '' })
const applied = ref({})
const rows = ref([])
const page = ref(1)

function load(target, query = applied.value) {
  const snapshot = { ...query }
  run(async () => {
    rows.value = await props.api(auditPath(snapshot, target))
    applied.value = snapshot
    page.value = target
  })
}

onMounted(() => load(1, filters.value))
</script>

<template>
  <section class="admin-card surface">
    <header class="admin-heading">
      <div>
        <h2>MCP 调用审计</h2>
        <p class="section-note">调用结果记录提交时的状态。展开关联记录可查看当前审批与会话状态。</p>
      </div>
    </header>
    <form class="admin-inline admin-filters" @submit.prevent="load(1, filters)">
      <label>场景标识<input v-model.trim="filters.agentId" placeholder="agentId" maxlength="64" /></label>
      <label>调用人<input v-model.trim="filters.rlzyId" placeholder="rlzy_id" maxlength="64" /></label>
      <label>工具名<input v-model.trim="filters.toolName" placeholder="精确匹配" /></label>
      <label>调用结果<select v-model="filters.outcome">
        <option value="">全部</option>
        <option v-for="(label, value) in outcomes" :key="value" :value="value">{{ label }}</option>
      </select></label>
      <button class="secondary-button" type="submit" :disabled="busy">查询</button>
    </form>
    <p v-if="error" class="form-error" role="alert">{{ error }}</p>
    <p v-else-if="busy" class="section-note" role="status">正在查询…</p>
    <p v-else-if="!rows.length" class="section-note">没有符合条件的记录。</p>
    <div v-if="rows.length" class="admin-table-scroll">
      <table aria-label="脱敏调用审计">
        <thead><tr>
          <th scope="col">时间 / 耗时</th><th scope="col">场景</th><th scope="col">调用人</th><th scope="col">工具 / Trace ID</th>
          <th scope="col">调用结果</th><th scope="col">关联记录</th>
        </tr></thead>
        <tbody>
          <tr v-for="row in rows" :key="row.id">
            <td>{{ formatTime(row.createdAt) }}<br /><small>{{ row.durationMs }} ms</small></td>
            <td>{{ row.agentId }}</td>
            <td>{{ row.rlzy_id }}</td>
            <td><code>{{ row.toolName }}</code><br /><small>{{ row.traceId }}</small></td>
            <td>{{ outcomes[row.outcome] }}<br /><small v-if="row.errorCode">{{ row.errorCode }}</small></td>
            <td>
              <details v-if="row.sessionKey">
                <summary>{{ row.decisionStatus || '查看关联' }}</summary>
                <p>审批单 {{ row.decisionId }}</p>
                <p>会话 {{ row.sessionKey }} · {{ row.runState || '已清理' }}</p>
                <a v-if="ownedChat(row, rlzyId)" class="context-link" :href="ownedChat(row, rlzyId)">查看我的会话</a>
              </details>
              <span v-else>—</span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <nav v-if="page > 1 || rows.length === PAGE_SIZE" class="admin-inline" aria-label="MCP 审计分页">
      <button class="secondary-button" type="button" :disabled="busy || page === 1" @click="load(page - 1)">上一页</button>
      <span>第 {{ page }} 页</span>
      <button class="secondary-button" type="button" :disabled="busy || rows.length < PAGE_SIZE" @click="load(page + 1)">下一页</button>
    </nav>
  </section>
</template>
