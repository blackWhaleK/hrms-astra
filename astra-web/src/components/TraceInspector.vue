<script setup>
import { computed, onMounted, ref } from 'vue'
import { decisionLabel, outputSummary, traceRoles } from '../traceRows.js'
import { duration, traceTime } from '../traceTiming.js'
import AstraIcon from './AstraIcon.vue'
import TraceDiff from './TraceDiff.vue'

const props = defineProps({
  scene: String,
  node: { type: Object, required: true },
  messages: { type: Array, required: true },
  requests: { type: Array, required: true },
})
defineEmits(['close'])
const dialog = ref()
onMounted(() => dialog.value.showModal())
const usage = computed(() => props.node.request?.usage)
const decisions = computed(() => props.node.decisions ?? (props.node.states ? [props.node] : []))
const active = ref('prompt')
const views = [
  ['prompt', '提示词'],
  ['tools', '工具'],
  ['messages', '消息'],
  ['usage', 'Token'],
  ['diff', '对比'],
]
const roles = { USER: '用户', ASSISTANT: '助手', TOOL: '工具' }
const count = new Intl.NumberFormat('zh-CN')
</script>

<template>
  <dialog ref="dialog" class="policy-drawer trace-inspector" aria-labelledby="inspection-title" @close="$emit('close')">
    <header class="timeline-card-heading">
      <h2 id="inspection-title">{{ node.request ? '模型请求' : node.toolName || traceRoles[node.role] }} #{{ node.seq }}</h2>
      <button class="icon-button" aria-label="关闭检视" @click="dialog.close()"><AstraIcon name="close" /></button>
    </header>
    <p class="section-note">
      第 {{ node.turn }} 轮 <template v-if="node.step">· 第 {{ node.step }} 步</template>
      <template v-if="node.kind"> · {{ node.kind === 'approval' ? '等待' : '耗时' }} {{ duration(node.duration) }}</template>
      <template v-if="node.stepDuration != null"> · 整步活跃 {{ duration(node.stepDuration) }}</template>
      <br>{{ traceTime(node.at) }} · {{ scene }}
    </p>
    <div v-if="!node.request" class="trace-inspector-list">
      <section v-if="node.kind === 'tool'" class="trace-record">
        <h3>调用标识 · {{ node.toolUseId }}</h3>
        <p v-if="node.effectEnd != null">副作用已结算 · {{ traceTime(node.effectEnd) }}</p>
        <p v-else-if="node.effectStart != null">已记录副作用意图，尚未结算</p>
        <p v-else>未记录副作用意图</p>
        <p class="section-note">{{ node.effectMeasured ? '按副作用执行区间计时' : '按调用至结果计时，扣除挂起等待' }}</p>
        <h3>结果摘要</h3>
        <p class="plain-text">{{ node.result || '暂无结果摘要' }}</p>
      </section>
      <p v-else class="plain-text">{{ node.text }}</p>
      <section v-for="decision in decisions" :key="decision.seq" class="trace-record">
        <h3>决策 · {{ decision.decisionId }}</h3>
        <p v-for="state in decision.states" :key="state.seq">
          #{{ state.seq }} · {{ decisionLabel(decision.toolName, state.status) }} ({{ state.status }}) · {{ traceTime(state.at) }}
        </p>
      </section>
    </div>
    <template v-else>
      <p class="section-note">
        场景 v{{ node.request.agentRevision }}
        <template v-if="node.request.agentId"> · {{ node.request.agentId }}</template>
        <template v-if="node.request.modelProvider"> · {{ node.request.modelProvider }}</template>
        <template v-if="node.request.model"> · {{ node.request.model }}</template>
      </p>
      <div class="trace-tabs" role="group" aria-label="推理检视内容">
        <button v-for="[key, label] in views" :key="key" type="button" class="secondary-button"
          :aria-pressed="active === key" @click="active = key">{{ label }}</button>
      </div>

      <div v-if="active === 'prompt'" class="trace-inspector-list">
        <article class="trace-record trace-output">
          <h3>助手输出摘要</h3>
          <p class="plain-text">{{ outputSummary(node) || '暂无输出摘要' }}</p>
        </article>
        <p v-if="!node.request.promptSections.length" class="section-note">此请求没有提示词分段快照。</p>
        <article v-for="(part, index) in node.request.promptSections" :key="index" class="trace-record">
          <h3>{{ part.name }}</h3>
          <p class="section-note">{{ part.source }} · 修订 {{ part.revision }}</p>
          <span class="section-note">SHA-256 </span><code>{{ part.sha256 }}</code>
          <pre v-if="part.text != null" class="plain-text">{{ part.text }}</pre>
          <p v-else class="section-note">正文未记录</p>
        </article>
      </div>

      <div v-else-if="active === 'tools'" class="trace-inspector-list">
        <section class="trace-record">
          <h3>本步披露的工具</h3>
          <p v-if="node.request.disclosedTools.length" class="plain-text">{{ node.request.disclosedTools.join(' · ') }}</p>
          <p v-else class="section-note">未披露工具。</p>
        </section>
        <section class="trace-record">
          <h3>本步加载的 Skills</h3>
          <ul v-if="node.request.loadedSkills.length">
            <li v-for="(skill, index) in node.request.loadedSkills" :key="index">
              {{ skill.skillId }} · 修订 {{ skill.revision ?? '未记录' }}
            </li>
          </ul>
          <p v-else class="section-note">未加载 Skill。</p>
        </section>
        <article v-for="tool in node.request.toolSchemas" :key="tool.name" class="trace-record">
          <h3>{{ tool.name }}</h3>
          <p v-if="tool.description" class="plain-text">{{ tool.description }}</p>
          <pre v-if="tool.inputSchema != null" class="plain-text">{{ JSON.stringify(tool.inputSchema, null, 2) }}</pre>
          <p v-else class="section-note">Schema 未记录</p>
        </article>
        <p v-if="node.request.disclosedTools.length && !node.request.toolSchemas.length" class="section-note">
          此请求仅保留工具名。
        </p>
      </div>

      <div v-else-if="active === 'messages'" class="trace-inspector-list">
        <p v-if="!messages.length" class="section-note">此请求没有前序消息。</p>
        <article v-for="message in messages" :key="message.seq" class="trace-record">
          <h3>{{ roles[message.role] }} · #{{ message.seq }}</h3>
          <p v-if="message.text" class="plain-text">{{ message.text }}</p>
          <ul v-if="message.tools.length">
            <li v-for="tool in message.tools" :key="tool.toolUseId">{{ tool.toolName }} · {{ tool.toolUseId }}</li>
          </ul>
        </article>
        <p v-if="node.request.messages?.compaction" class="section-note">本次请求用于生成上下文压缩摘要。</p>
      </div>
      <template v-else-if="active === 'usage'">
        <table v-if="usage" class="trace-usage" aria-label="Token 用量">
          <tbody>
            <tr><th scope="row">输入 Token</th><td>{{ count.format(usage.inputTokens) }}</td></tr>
            <tr><th scope="row">输出 Token</th><td>{{ count.format(usage.outputTokens) }}</td></tr>
            <tr><th scope="row">合计</th><td>{{ count.format(usage.inputTokens + usage.outputTokens) }}</td></tr>
          </tbody>
        </table>
        <p v-else class="section-note">Token 用量未记录</p>
      </template>
      <TraceDiff v-else :node="node" :requests="requests" />
    </template>
  </dialog>
</template>
