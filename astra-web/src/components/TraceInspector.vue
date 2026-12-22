<script setup>
import { ref } from 'vue'
import TraceDiff from './TraceDiff.vue'

defineProps({
  node: { type: Object, required: true },
  messages: { type: Array, required: true },
  requests: { type: Array, required: true },
})
const active = ref('prompt')
const views = [
  ['prompt', 'System Prompt'],
  ['tools', 'Tools 与 Skills'],
  ['messages', 'Messages'],
  ['diff', '版本 Diff'],
]
const roles = { USER: '用户', ASSISTANT: '助手', TOOL: '工具' }
const count = new Intl.NumberFormat('zh-CN')
</script>

<template>
  <section class="surface trace-inspector" aria-label="单步推理检视">
    <header>
      <h2>单步推理 #{{ node.seq }}</h2>
      <p class="section-note">
        回合 {{ node.turn }} · 步骤 {{ node.step }} · 场景 v{{ node.request.agentRevision }}
        <template v-if="node.request.agentId"> · {{ node.request.agentId }}</template>
        <template v-if="node.request.modelProvider"> · {{ node.request.modelProvider }}</template>
        <template v-if="node.request.model"> · {{ node.request.model }}</template>
      </p>
    </header>

    <dl v-if="node.request.usage" class="trace-usage" aria-label="Token 用量">
      <div><dt>输入 Token</dt><dd>{{ count.format(node.request.usage.inputTokens) }}</dd></div>
      <div><dt>输出 Token</dt><dd>{{ count.format(node.request.usage.outputTokens) }}</dd></div>
      <div><dt>合计</dt><dd>{{ count.format(node.request.usage.inputTokens + node.request.usage.outputTokens) }}</dd></div>
    </dl>
    <p v-else class="section-note">Token 用量未记录</p>

    <div class="trace-tabs" role="group" aria-label="推理检视内容">
      <button v-for="[key, label] in views" :key="key" type="button" class="secondary-button"
        :aria-pressed="active === key" @click="active = key">{{ label }}</button>
    </div>

    <div v-if="active === 'prompt'" class="trace-inspector-list">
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
    <TraceDiff v-else :node="node" :requests="requests" />
  </section>
</template>
