<script setup>
import { computed, onScopeDispose } from 'vue'
import { ADMIN_SECTIONS, adminHref } from '../admin.js'
import { createApi } from '../api.js'
import CatalogPanel from './admin/CatalogPanel.vue'
import McpPanel from './admin/McpPanel.vue'
import PluginPanel from './admin/PluginPanel.vue'
import PolicyPanel from './admin/PolicyPanel.vue'
import ApprovalConfigPanel from './admin/ApprovalConfigPanel.vue'
import ReconcilePanel from './admin/ReconcilePanel.vue'
import ReportPanel from './admin/ReportPanel.vue'
import '../admin.css'

const props = defineProps({
  rlzyId: { type: String, required: true },
  section: { type: String, required: true },
})
const request = createApi(props.rlzyId)
const lifetime = new AbortController()
const api = (path, options = {}) => request(path, { ...options, signal: options.signal ?? lifetime.signal })
onScopeDispose(() => lifetime.abort())
const versioned = computed(() => ['agents', 'skills', 'tools'].includes(props.section))
</script>

<template>
  <div class="admin">
    <nav class="admin-nav surface" aria-label="管理后台导航">
      <a v-for="[key, label] in ADMIN_SECTIONS" :key="key" :href="adminHref(key)"
         :aria-current="section === key ? 'page' : undefined">{{ label }}</a>
    </nav>
    <CatalogPanel v-if="versioned" :key="section" :type="section" :api="api" />
    <McpPanel v-else-if="section === 'mcp'" :api="api" :rlzy-id="rlzyId" />
    <PluginPanel v-else-if="section === 'plugins'" :api="api" />
    <PolicyPanel v-else-if="section === 'policies'" :api="api" />
    <ApprovalConfigPanel v-else-if="section === 'approval'" :api="api" />
    <ReconcilePanel v-else-if="section === 'reconcile'" :api="api" />
    <ReportPanel v-else :key="section" :type="section" :api="api" />
  </div>
</template>
