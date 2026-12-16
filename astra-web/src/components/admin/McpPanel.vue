<script setup>
import { computed, onMounted, ref } from 'vue'
import { exposureBlock, MCP_TOOLS, setExposure } from '../../mcp.js'
import { useAdminAction } from '../../composables/useAdminAction.js'
import McpAudits from './McpAudits.vue'

const props = defineProps({ api: { type: Function, required: true }, rlzyId: { type: String, required: true } })
const { busy, error, notice, run } = useAdminAction()
const tools = ref([])
const search = ref('')
const exposed = computed(() => tools.value.filter(tool => tool.exposed).length)
const visible = computed(() => tools.value.filter(tool => tool.toolName.toLowerCase().includes(search.value.toLowerCase())))

function refresh() {
  run(async () => { tools.value = await props.api(MCP_TOOLS) })
}

function toggle(tool) {
  const enabled = !tool.exposed
  run(async () => {
    const updated = await setExposure(props.api, tool.toolName, enabled)
    tools.value = tools.value.map(item => item.toolName === tool.toolName ? updated : item)
  }, tool.toolName + (enabled ? ' 已允许 MCP 暴露。' : ' 已关闭 MCP 暴露。'))
}

onMounted(refresh)
</script>

<template>
  <section class="admin-card surface">
    <header class="admin-heading">
      <div>
        <h2>MCP 对外暴露</h2>
        <p class="section-note">新工具默认关闭。开启后，调用人仍须通过角色和数据范围校验。</p>
      </div>
      <button class="secondary-button" type="button" :disabled="busy" @click="refresh">刷新工具</button>
    </header>
    <div class="admin-inline">
      <input v-model.trim="search" type="search" aria-label="搜索工具名" placeholder="搜索工具名" />
      <span class="section-note">已开启 {{ exposed }} / {{ tools.length }} 项</span>
    </div>
    <p v-if="error" class="form-error" role="alert">{{ error }}</p>
    <p v-if="notice" class="admin-notice" role="status">{{ notice }}</p>
    <p v-if="!visible.length && !error" class="section-note">{{ busy ? '正在加载工具…' : '没有匹配的工具。' }}</p>
    <div v-if="visible.length" class="admin-table-scroll">
      <table aria-label="工具暴露设置">
        <thead><tr>
          <th scope="col">工具 / 来源</th><th scope="col">风险与敏感级别</th>
          <th scope="col">可用角色</th><th scope="col">允许 MCP 暴露</th>
        </tr></thead>
        <tbody>
          <tr v-for="tool in visible" :key="tool.toolName">
            <td><code>{{ tool.toolName }}</code>
              <small>{{ tool.source === 'DECLARATIVE' ? '声明式 HTTP' : tool.source }} · {{ tool.revision }}</small>
            </td>
            <td>
              <span class="mcp-tag" :class="{ risk: !tool.meta.readOnly }">{{ tool.meta.readOnly ? '只读' : '写入' }}</span>
              <span class="mcp-tag" :class="{ risk: tool.meta.sensitivity === 'L4' }">{{ tool.meta.sensitivity }}</span>
              <small v-if="!tool.meta.readOnly">需走审批组异步确认</small>
              <small v-if="tool.meta.sensitivity === 'L4'">仅返回安全摘要，零金额明文</small>
            </td>
            <td>{{ tool.meta.requiredRoles.join('、') || '全部角色' }}</td>
            <td>
              <button type="button" class="mcp-switch" role="switch" :aria-checked="tool.exposed"
                      :aria-label="'允许 MCP 暴露 ' + tool.toolName" :disabled="busy || !!exposureBlock(tool)" @click="toggle(tool)">
                {{ tool.exposed ? '开启' : '关闭' }}
              </button>
              <small v-if="tool.exposed && !tool.enabled">工具已停用，当前不可调用</small>
              <small v-else-if="exposureBlock(tool)">{{ exposureBlock(tool) }}</small>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
  <McpAudits :api="api" :rlzy-id="rlzyId" />
</template>

<style scoped>
small { display: block; margin-top: 5px; color: var(--muted); }
.mcp-tag {
  display: inline-block;
  background: var(--accent-wash);
  color: var(--accent);
  border-radius: 5px;
  font-size: .78rem;
  padding: 3px 7px;
  margin-right: 5px;
  white-space: nowrap;
}
.risk { background: #fff1d9; color: #854502; }
.mcp-switch {
  display: inline-flex;
  gap: 7px;
  align-items: center;
  white-space: nowrap;
  border-radius: 20px;
  padding: 6px 11px;
  border: 1px solid var(--border);
  background: white;
  color: var(--muted);
}
.mcp-switch::before { content: ''; width: 10px; height: 10px; border-radius: 50%; background: currentColor; }
.mcp-switch[aria-checked="true"] { background: var(--accent); color: white; border-color: var(--accent); }
.mcp-switch[aria-checked="true"]::before { order: 1; }
</style>
