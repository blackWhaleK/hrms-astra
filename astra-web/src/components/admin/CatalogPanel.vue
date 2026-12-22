<script setup>
import { computed, onMounted, ref } from 'vue'
import { ROLES, adminPath, catalogPath, draftEditor, editorDraft, parseObject } from '../../admin.js'
import { useAdminAction } from '../../composables/useAdminAction.js'
import { stableJson } from '../../traceDiff.js'
import AdminAgentFields from './AdminAgentFields.vue'
import AdminToolFields from './AdminToolFields.vue'
import AgentPromptPreview from './AgentPromptPreview.vue'
import VersionHistory from './VersionHistory.vue'

const props = defineProps({ api: { type: Function, required: true }, type: { type: String, required: true } })
const title = { agents: '场景编排', skills: 'Skill 技能库', tools: '声明式 HTTP 工具' }[props.type]
const rows = ref([])
const entry = ref(null)
const revisions = ref([])
const editor = ref(draftEditor(props.type))
const header = ref(newHeader())
const baseline = ref('')
const previewChoices = ref({ tools: [], skills: [] })
const changelog = ref('')
const sample = ref('{}')
const trial = ref(null)
const { busy, error, notice, run } = useAdminAction()
const creating = ref(false)
const dirty = computed(() => stableJson(editor.value) !== baseline.value)
const path = (id, operation) => catalogPath(props.type, id, operation)

function newHeader() {
  return { id: props.type === 'tools' ? 'ext_hr_' : '', name: '', description: '', allowedRoles: ['EMPLOYEE'] }
}

function reset(row, revision) {
  editor.value = draftEditor(props.type, row, revision)
  baseline.value = stableJson(editor.value)
  trial.value = null
  changelog.value = ''
}

function createDraft() {
  creating.value = true
  entry.value = null
  revisions.value = []
  header.value = newHeader()
  reset(null)
}

async function loadRevision(id, number) {
  return props.api(path(id, 'revisions') + '/' + number)
}

async function open(id) {
  const [row, history] = await Promise.all([props.api(path(id)), props.api(path(id, 'revisions'))])
  const revision = !row.draft && row.activeRevision ? await loadRevision(id, row.activeRevision) : null
  creating.value = false
  entry.value = row
  revisions.value = history
  reset(row, revision)
}

async function loadChoices() {
  const [plugins, tools, skills] = await Promise.all([
    props.api(adminPath('plugins')), props.api(adminPath('declarative-tools')), props.api(adminPath('skills')),
  ])
  const groups = plugins.map(plugin => ({
    name: plugin.name,
    tools: plugin.tools.map(tool => ({ id: tool.schema.name, name: tool.schema.name,
      enabled: plugin.enabled, outward: tool.meta.outward })),
  }))
  if (tools.length) {
    groups.push({ name: '声明式 HTTP 工具', tools: tools.map(tool => ({
      id: tool.id, name: tool.name, enabled: tool.enabled && tool.activeRevision > 0,
    })) })
  }
  previewChoices.value = {
    tools: groups,
    skills: skills.map(skill => ({ ...skill, enabled: skill.enabled && skill.activeRevision > 0 })),
  }
}

function refresh() {
  run(async () => {
    rows.value = await props.api(path())
    if (props.type === 'agents') await loadChoices()
    const id = entry.value?.id ?? rows.value[0]?.id
    if (id) await open(id)
    else createDraft()
  })
}

function save() {
  run(async () => {
    const draft = editorDraft(props.type, editor.value)
    if (creating.value) {
      const row = await props.api(path(), { method: 'POST', body: { ...header.value, draft } })
      rows.value = [...rows.value, row].sort((left, right) => left.id.localeCompare(right.id))
      await open(row.id)
    } else {
      entry.value = await props.api(path(entry.value.id, 'draft'), {
        method: 'PUT', body: { expectedUpdatedAt: entry.value.updatedAt, draft },
      })
      baseline.value = stableJson(editor.value)
      trial.value = null
    }
  }, '草稿已保存。')
}

function mutate(operation, fields, message) {
  run(async () => {
    const id = entry.value.id
    const row = await props.api(path(id, operation), {
      method: 'POST', body: { ...fields, expectedUpdatedAt: entry.value.updatedAt },
    })
    rows.value = rows.value.map(item => item.id === id ? row : item)
    await open(id)
  }, message)
}

function editVersion(number) {
  run(async () => {
    const revision = await loadRevision(entry.value.id, number)
    editor.value = draftEditor(props.type, null, revision)
    trial.value = null
  }, '已载入历史修订，可编辑并保存为草稿。')
}

function testTool() {
  run(async () => {
    trial.value = await props.api(path(entry.value.id, 'test'), {
      method: 'POST', body: { expectedUpdatedAt: entry.value.updatedAt, arguments: parseObject(sample.value) },
    })
  })
}

onMounted(refresh)
</script>

<template>
  <div class="admin-layout">
    <aside class="admin-index surface" :aria-label="title + '目录'">
      <div class="admin-heading"><h2>{{ title }}</h2><button class="secondary-button" type="button" :disabled="busy" @click="createDraft">新建</button></div>
      <button v-for="row in rows" :key="row.id" class="admin-item" type="button" :disabled="busy"
              :aria-current="entry?.id === row.id ? 'true' : undefined" @click="run(() => open(row.id))">
        <strong>{{ row.name }}</strong>
        <small>{{ row.id }} · {{ row.activeRevision ? 'v' + row.activeRevision : '未发布' }}{{ row.enabled ? '' : ' · 停用' }}</small>
      </button>
      <button class="secondary-button admin-refresh" type="button" :disabled="busy" @click="refresh">刷新目录</button>
    </aside>
    <section class="admin-card surface">
      <p v-if="error" class="form-error" role="alert">{{ error }}</p>
      <p v-if="notice" class="admin-notice" role="status">{{ notice }}</p>
      <p v-if="!entry && !creating && busy" class="section-note" role="status">正在加载配置…</p>
      <template v-if="entry || creating">
        <header class="admin-heading">
          <div>
            <h2>{{ creating ? '新建' + title : entry.name }}</h2>
            <p v-if="entry" class="section-note">{{ entry.id }} · {{ entry.activeRevision ? '生效版本 v' + entry.activeRevision : '未发布' }} · {{ entry.enabled ? '启用' : '停用' }}</p>
          </div>
          <button v-if="entry" type="button" class="secondary-button" :disabled="busy || dirty"
                  @click="mutate('toggle', { enabled: !entry.enabled }, '已更新启用状态。')">{{ entry.enabled ? '停用' : '启用' }}</button>
        </header>
        <div :class="{ 'admin-editor-grid': type === 'agents' }">
          <form class="admin-form" @submit.prevent="save">
            <fieldset :disabled="busy" class="admin-form-content">
              <template v-if="creating">
                <div class="admin-fields">
                  <label>{{ type === 'agents' ? '场景标识' : '标识' }}<input v-model.trim="header.id" required maxlength="64" pattern="[A-Za-z0-9][A-Za-z0-9_.\-]{0,63}" /></label>
                  <label>{{ type === 'agents' ? '场景名称' : '显示名称' }}<input v-model.trim="header.name" required maxlength="128" /></label>
                </div>
                <template v-if="type === 'agents'">
                  <label>场景描述<input v-model.trim="header.description" maxlength="512" /></label>
                  <fieldset><legend>可用角色</legend>
                    <div class="admin-inline"><label v-for="role in ROLES" :key="role" class="admin-check">
                      <input v-model="header.allowedRoles" type="checkbox" :value="role" /> {{ role }}
                    </label></div>
                  </fieldset>
                </template>
              </template>
              <AdminAgentFields v-if="type === 'agents'" v-model="editor" :choices="previewChoices" />
              <AdminToolFields v-else-if="type === 'tools'" :key="entry?.id || 'new'" v-model="editor" />
              <template v-else>
                <label>触发条件描述<textarea v-model="editor.description" required rows="3" maxlength="1024" /></label>
                <label>激活模式<select v-model="editor.activationMode">
                  <option value="ALWAYS">始终注入</option><option value="ON_DEMAND">按需加载</option>
                </select></label>
                <label>Markdown 正文<textarea v-model="editor.markdownBody" class="admin-code" rows="12" maxlength="131072" required /></label>
              </template>
              <div class="admin-inline"><button type="submit" class="primary-button">{{ creating ? '创建草稿' : '保存草稿' }}</button></div>
            </fieldset>
          </form>
          <AgentPromptPreview v-if="type === 'agents'" :api="api" :id="entry?.id || ''" :draft="editor" />
        </div>
        <details v-if="entry && type === 'tools'" class="admin-history">
          <summary>连通性试调</summary>
          <form class="admin-form" @submit.prevent="testTool">
            <p class="section-note">许可路径的只读 GET 在线试调。POST 和写工具只预览模板。</p>
            <label>示例入参（JSON）<textarea v-model="sample" class="admin-code" rows="4" required /></label>
            <div class="admin-inline"><button class="secondary-button" :disabled="busy || dirty || !entry.draft">试调已保存草稿</button></div>
            <template v-if="trial">
              <p role="status">{{ trial.mode === 'ONLINE' ? '在线试调完成' : '离线校验完成' }}</p>
              <pre v-if="trial.mode === 'ONLINE'">{{ trial.projectedResult }}</pre>
              <pre v-else>{{ stableJson({ path: trial.path, query: trial.query, body: trial.body, summary: trial.summary }) }}</pre>
            </template>
          </form>
        </details>
        <form v-if="entry" class="admin-inline admin-release" @submit.prevent="mutate('publish', { changelog }, '新版本已发布。')">
          <label>发布说明（Changelog）<input v-model.trim="changelog" maxlength="512" :disabled="busy || !entry.draft" required /></label>
          <button class="primary-button" :disabled="busy || dirty || !entry.draft">发布新版本</button>
          <p v-if="dirty" class="section-note">发布前请保存编辑。</p>
        </form>
        <VersionHistory v-if="entry" :key="entry.id" :api="api" :type="type" :entry="entry" :revisions="revisions"
                        :disabled="busy || dirty" @edit-version="editVersion"
                        @rollback="revision => mutate('rollback', { revision }, '已切换生效版本。')" />
      </template>
    </section>
  </div>
</template>
