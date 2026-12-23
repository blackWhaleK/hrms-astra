<script setup>
import { computed, onMounted, ref } from 'vue'
import { blocksMcp, effectLabel, exposureBlock, exposureIssue, matchesScene, MCP_SCENES, setExposure } from '../../mcp.js'
import { useAdminAction } from '../../composables/useAdminAction.js'
import McpAudits from './McpAudits.vue'

const props = defineProps({ api: { type: Function, required: true }, rlzyId: { type: String, required: true } })
const { busy, error, notice, run } = useAdminAction()
const scenes = ref([])
const search = ref('')
const exposed = computed(() => scenes.value.filter(scene => scene.exposed).length)
const visible = computed(() => scenes.value.filter(scene => matchesScene(scene, search.value)))

function refresh() {
  run(async () => { scenes.value = await props.api(MCP_SCENES) })
}

function toggle(scene) {
  if (exposureBlock(scene)) return
  const enabled = !scene.exposed
  run(async () => {
    const updated = await setExposure(props.api, scene.agentId, enabled)
    scenes.value = scenes.value.map(item => item.agentId === scene.agentId ? updated : item)
  }, scene.name + (enabled ? ' 已允许 MCP 暴露。' : ' 已关闭 MCP 暴露。'))
}

onMounted(refresh)
</script>

<template>
  <section class="admin-card surface">
    <header class="admin-heading">
      <div>
        <h2>MCP 场景暴露</h2>
        <p class="section-note">新场景默认关闭。在“场景编排”发布或回滚版本后，端点随即使用该版本的工具。调用时仍会校验角色和数据范围。</p>
      </div>
      <button class="secondary-button" type="button" :disabled="busy" @click="refresh">刷新场景</button>
    </header>
    <div class="admin-inline">
      <input v-model.trim="search" type="search" aria-label="搜索场景名称、标识或工具名" placeholder="搜索场景名称、标识或工具名" />
      <span class="section-note">已开启 {{ exposed }} / {{ scenes.length }} 个场景</span>
    </div>
    <p v-if="error" class="form-error" role="alert">{{ error }}</p>
    <p v-if="notice" class="admin-notice" role="status">{{ notice }}</p>
    <p v-if="!visible.length && !error" class="section-note">{{ busy ? '正在加载场景…' : '没有匹配的场景。' }}</p>
    <article v-for="scene in visible" :key="scene.agentId" class="mcp-scene">
      <header class="admin-heading">
        <div>
          <h3>{{ scene.name }} <span class="mcp-tag">{{ scene.activeRevision > 0 ? 'v' + scene.activeRevision : '未发布' }}</span></h3>
          <small>场景标识 · {{ scene.agentId }}</small>
          <small>允许角色 · {{ scene.allowedRoles.join('、') || '无' }}</small>
        </div>
        <button type="button" class="mcp-switch" role="switch" :aria-checked="scene.exposed"
                :aria-label="'允许 MCP 暴露 ' + scene.agentId" :disabled="busy || !!exposureBlock(scene)" @click="toggle(scene)">
          允许 MCP 暴露 · {{ scene.exposed ? '已开启' : '已关闭' }}
        </button>
      </header>
      <code>POST {{ scene.endpointPath }}</code>
      <p v-if="exposureIssue(scene)" class="form-error">
        {{ exposureIssue(scene) }}，{{ scene.exposed ? '暴露开关仍开启，可点击关闭。' : '暂不能开启暴露。' }}
      </p>
      <ul v-if="scene.tools.length" aria-label="生效版本绑定工具">
        <li v-for="tool in scene.tools" :key="tool.toolName">
          <code>{{ tool.toolName }}</code>
          <span class="mcp-tag" :class="{ risk: !tool.meta.readOnly }">{{ effectLabel(tool.meta) }}</span>
          <span class="mcp-tag" :class="{ risk: tool.meta.sensitivity === 'L4' }">{{ tool.meta.sensitivity }}</span>
          <small>{{ tool.source === 'DECLARATIVE' ? '声明式 HTTP' : tool.source }} · {{ tool.revision }} · {{ tool.meta.requiredRoles.join('、') || '全部角色' }}</small>
          <small v-if="blocksMcp(tool.meta)" class="warning">不支持无状态 MCP 暴露</small>
          <small v-else-if="tool.meta.outward">需走审批组异步确认</small>
          <small v-if="tool.meta.sensitivity === 'L4'">仅返回安全摘要，零金额明文</small>
          <small v-if="!tool.enabled" class="warning">底层工具或插件已停用，当前不可调用</small>
          <small v-if="!tool.covered && !blocksMcp(tool.meta)" class="warning">缺少审批兜底，当前不可调用</small>
        </li>
      </ul>
      <small v-else>暂无生效的工具绑定。</small>
    </article>
  </section>
  <McpAudits :api="api" :rlzy-id="rlzyId" />
</template>

<style scoped>
input[type="search"] { width: min(100%, 20rem); }
.mcp-scene { border-top: 1px solid var(--border); padding-top: 18px; overflow-wrap: anywhere; }
.mcp-scene header { flex-wrap: wrap; margin-bottom: 10px; }
ul { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 19rem), 1fr)); gap: 12px; padding: 0; margin-bottom: 0; list-style: none; }
li { padding: 10px; border: 1px solid var(--border); border-radius: 7px; }
li code { margin-right: 6px; }
small.warning { color: #854502; }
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
