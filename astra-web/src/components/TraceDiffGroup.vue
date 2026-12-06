<script setup>
import { ref } from 'vue'

const props = defineProps({ group: { type: Object, required: true } })
const open = ref(props.group.status !== 'same')
const statuses = {
  same: '相同', added: '新增', removed: '移除', changed: '有变更', missing: '快照缺失',
}
const signs = { same: ' ', add: '+', remove: '−' }
</script>

<template>
  <details class="trace-record trace-diff-group" :open="open" @toggle="open = $event.target.open">
    <summary>
      <strong>{{ group.title }}</strong>
      <span v-if="group.source" class="section-note"> · {{ group.source }}</span>
      <span class="section-note"> · {{ statuses[group.status] }}</span>
    </summary>
    <template v-if="open">
      <p v-if="group.left?.revision != null || group.right?.revision != null" class="section-note">
        基准修订 {{ group.left?.revision ?? '无' }} → 当前修订 {{ group.right?.revision ?? '无' }}
      </p>
      <p v-if="group.status === 'missing'" class="section-note">其中一侧缺少可比较的快照。</p>
      <template v-else>
        <p v-if="group.coarse" class="section-note">大段变更按区块显示。</p>
        <ol v-if="group.rows.length" class="trace-diff-lines" aria-label="行级变更">
          <li v-for="(line, index) in group.rows" :key="index" :data-change="line.type">
            <span class="trace-diff-number">{{ line.oldLine }}</span>
            <span class="trace-diff-number">{{ line.newLine }}</span>
            <span aria-hidden="true">{{ signs[line.type] }}</span>
            <span v-if="line.type !== 'same'" class="sr-only">{{ line.type === 'add' ? '新增' : '删除' }}</span>
            <code>{{ line.text }}</code>
          </li>
        </ol>
        <p v-else class="section-note">此项正文为空。</p>
      </template>
    </template>
  </details>
</template>
