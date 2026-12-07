<script setup>
import { onMounted, ref } from 'vue'
import { adminPath } from '../../admin.js'
import { useAdminAction } from '../../composables/useAdminAction.js'

const props = defineProps({ api: { type: Function, required: true } })
const documents = ref([])
const selection = ref(null)
const draft = ref(emptyDraft())
const fileLabel = ref('')
const { busy, error, notice, run } = useAdminAction()
const statuses = { PENDING: '待索引', INDEXED: '已索引', FAILED: '索引失败', INDEXING: '索引中' }
const path = (id, operation) => adminPath('policy-documents', id, operation)

function emptyDraft() {
  return { docId: '', title: '', category: '', visibility: 'ALL', rawContent: '' }
}

async function load() {
  documents.value = await props.api(path())
}

function create() {
  selection.value = null
  draft.value = emptyDraft()
  fileLabel.value = ''
}

async function open(row) {
  const document = await props.api(path(row.docId))
  selection.value = row
  draft.value = { ...document }
  fileLabel.value = ''
}

function refresh() {
  run(async () => {
    await load()
    const row = documents.value.find(document => document.docId === selection.value?.docId)
    if (row) await open(row)
  })
}

function importFile(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  run(async () => {
    if (!/\.(md|markdown|txt)$/i.test(file.name) || file.size > 512 * 1024) {
      throw { status: 400 }
    }
    draft.value.rawContent = await file.text()
    fileLabel.value = file.name
  })
}

function save() {
  run(async () => {
    const previous = selection.value
    const status = await props.api(path(previous?.docId), {
      method: previous ? 'PUT' : 'POST',
      body: { ...draft.value, expectedVersion: draft.value.version },
    })
    await load()
    await open(status)
  }, '制度已保存。')
}

function reindex() {
  run(async () => {
    const status = await props.api(path(selection.value.docId, 'reindex'), { method: 'POST' })
    selection.value = status
    await load()
  })
}

onMounted(refresh)
</script>

<template>
  <div class="admin-layout">
    <aside class="admin-index surface">
      <div class="admin-heading"><h2>制度库</h2><button type="button" class="secondary-button" :disabled="busy" @click="create">新增</button></div>
      <button type="button" v-for="row in documents" :key="row.docId" class="admin-item" :disabled="busy"
              :aria-current="selection?.docId === row.docId ? 'true' : undefined" @click="run(() => open(row))">
        <strong>{{ row.title }}</strong><small>{{ statuses[row.indexStatus] ?? row.indexStatus }} · {{ row.category }}</small>
      </button>
      <button type="button" class="secondary-button admin-refresh" :disabled="busy" @click="refresh">刷新</button>
    </aside>
    <section class="admin-card surface">
      <header class="admin-heading">
        <div><h2>{{ selection?.title || '新增制度' }}</h2>
          <p v-if="selection" class="section-note">{{ statuses[selection.indexStatus] ?? selection.indexStatus }} · {{ selection.chunkCount }} 个切块</p>
        </div>
        <button v-if="selection" type="button" class="secondary-button" :disabled="busy" @click="reindex">重索引</button>
      </header>
      <p v-if="error" class="form-error" role="alert">{{ error }}</p>
      <p v-if="notice" class="admin-notice" role="status">{{ notice }}</p>
      <p v-if="selection?.indexStatus === 'FAILED'" class="form-error" role="status">索引同步失败。可点击重索引重试。</p>
      <form class="admin-form" @submit.prevent="save">
        <fieldset class="admin-form-content" :disabled="busy">
          <div class="admin-fields">
            <label>制度标识<input v-model.trim="draft.docId" :readonly="Boolean(selection)" maxlength="64" required /></label>
            <label>标题<input v-model.trim="draft.title" maxlength="256" required /></label>
            <label>分类<input v-model.trim="draft.category" maxlength="64" required /></label>
            <label>可见范围<select v-model="draft.visibility">
              <option value="ALL">全员</option><option value="MANAGER">经理与授权人力角色</option>
              <option value="HR">授权人力角色</option>
            </select></label>
          </div>
          <label>导入 Markdown 或纯文本<input type="file" accept=".md,.markdown,.txt,text/plain,text/markdown" @change="importFile" />
            <small v-if="fileLabel">{{ fileLabel }}</small></label>
          <label>制度正文<textarea v-model="draft.rawContent" class="admin-code" rows="13" required maxlength="131072" /></label>
          <div class="admin-inline"><button class="primary-button" type="submit">{{ selection ? '保存更新' : '上传并索引' }}</button></div>
        </fieldset>
      </form>
    </section>
  </div>
</template>
