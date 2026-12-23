<script setup>
import { computed, inject } from 'vue'
import { workspaceKey } from '../composables/useWorkspaceFiles.js'
import MarkdownText from './MarkdownText.vue'

const { state, preview, flip } = inject(workspaceKey)
const page = computed(() => state.page)
const text = computed(() => page.value.content.map(item => item.text ?? item).join('\n'))
const unit = computed(() => ({ pdf: '页', docx: '段' })[page.value.format] ?? '行')

function display(cell) {
  if (cell?.formula) return '=' + cell.formula + '  ' + (cell.value ?? '')
  return cell
}
</script>

<template>
  <template v-if="page">
    <div class="inline-controls">
      <label v-if="page.sheets?.length">工作表
        <select :value="page.sheet" :disabled="state.busy" @change="preview(state.path, $event.target.value)">
          <option v-for="name in page.sheets" :key="name">{{ name }}</option>
        </select>
      </label>
      <small>{{ page.totalUnits ? page.range.start + '–' + page.range.end : 0 }} / {{ page.totalUnits }} {{ unit }}</small>
      <button class="secondary-button" :disabled="state.busy || !state.history.length" @click="flip(false)">上一页</button>
      <button class="secondary-button" :disabled="state.busy || !page.hasMore" @click="flip(true)">下一页</button>
    </div>
    <section :key="page.sheet + ':' + page.range.start" class="preview-body" aria-label="文档内容">
      <p v-if="!page.content.length" class="section-note">暂无内容</p>
      <MarkdownText v-else-if="page.format === 'md'" :text="text" />
      <div v-else-if="['csv', 'xlsx'].includes(page.format)" class="table-scroll">
        <table><tbody>
          <tr v-for="(row, index) in page.content" :key="index">
            <th scope="row">{{ page.range.start + index }}</th>
            <td v-for="(cell, col) in row" :key="col">{{ display(cell) }}</td>
          </tr>
        </tbody></table>
      </div>
      <pre v-else class="plain-text">{{ text || '本页没有可提取的文字' }}</pre>
    </section>
  </template>
</template>
