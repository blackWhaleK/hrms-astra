<script setup>
import { onMounted, ref } from 'vue'
import { effectLabel } from '../../mcp.js'
import { adminPath } from '../../admin.js'
import { useAdminAction } from '../../composables/useAdminAction.js'

const props = defineProps({ api: { type: Function, required: true } })
const plugins = ref([])
const { busy, error, notice, run } = useAdminAction()

function refresh() {
  run(async () => { plugins.value = await props.api(adminPath('plugins')) })
}

function toggle(plugin) {
  run(async () => {
    const row = await props.api(adminPath('plugins', plugin.pluginId, 'toggle'), {
      method: 'POST', body: { enabled: !plugin.enabled },
    })
    plugins.value = plugins.value.map(item => item.pluginId === row.pluginId ? row : item)
  }, '已更新插件状态。后续场景发布会采用该状态。')
}

onMounted(refresh)
</script>

<template>
  <section class="admin-card surface">
    <header class="admin-heading">
      <h2>代码插件</h2><button type="button" class="secondary-button" :disabled="busy" @click="refresh">刷新</button>
    </header>
    <p v-if="error" class="form-error" role="alert">{{ error }}</p>
    <p v-if="notice" class="admin-notice" role="status">{{ notice }}</p>
    <p v-if="busy && !plugins.length" class="section-note">正在加载插件…</p>
    <article v-for="plugin in plugins" :key="plugin.pluginId" class="admin-entry">
      <header class="admin-heading">
        <div><h3>{{ plugin.name }}</h3><p class="section-note">{{ plugin.pluginId }} · {{ plugin.version }} · {{ plugin.enabled ? '启用' : '停用' }}</p></div>
        <button class="secondary-button" type="button" :disabled="busy" @click="toggle(plugin)">{{ plugin.enabled ? '停用' : '启用' }}</button>
      </header>
      <p>{{ plugin.description }}</p>
      <details class="admin-detail">
        <summary>工具清单 <small>{{ plugin.tools.length }} 项</small></summary>
        <ul class="admin-tool-list">
          <li v-for="tool in plugin.tools" :key="tool.schema.name">
            <code>{{ tool.schema.name }}</code>
            <span class="section-note">{{ tool.meta.sensitivity }} · {{ effectLabel(tool.meta) }}</span>
            <p>{{ tool.schema.description }}</p>
          </li>
        </ul>
      </details>
    </article>
  </section>
</template>
