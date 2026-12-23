<script setup>
import { computed, onBeforeUnmount, ref } from 'vue'
import { createApi, sessionPath } from '../api.js'
import { chatHref } from '../sessionRoutes.js'
import { suggestions } from '../scenes.js'
import MessageComposer from './MessageComposer.vue'
import AstraLogo from './AstraLogo.vue'
import AstraIcon from './AstraIcon.vue'

const TITLE_LENGTH = 48
const props = defineProps({ profile: Object, clientId: String, agentId: String })
const emit = defineEmits(['starting', 'created', 'scene'])
const composer = ref()
const agent = computed(() => props.profile.agents?.find(item => item.agentId === props.agentId))
const api = createApi(props.profile.rlzy_id)
const lifetime = new AbortController()
const { signal } = lifetime
const session = ref(null)

async function send(command) {
  // 首条消息回执丢失时，重试仍向已创建的会话提交同一命令。
  if (!session.value) {
    emit('starting', true)
    const label = command.text || command.attachments[0].split('/').at(-1)
    const title = Array.from(label.replace(/\s+/g, ' ')).slice(0, TITLE_LENGTH).join('')
    try {
      session.value = await api('/sessions', { method: 'POST', body: { agentId: props.agentId, title }, signal })
      signal.throwIfAborted()
      emit('created', session.value)
    } catch (failure) {
      if (!signal.aborted) emit('starting', false)
      throw failure
    }
  }
  await api(sessionPath(session.value.sessionKey) + '/messages', { method: 'POST', body: command, signal })
  if (!signal.aborted) window.location.hash = chatHref(session.value)
}
onBeforeUnmount(() => lifetime.abort())
</script>

<template>
  <section class="welcome">
    <svg class="orbit" viewBox="0 0 680 213" aria-hidden="true">
      <defs>
        <radialGradient id="aura">
          <stop stop-color="#83c5ff" stop-opacity=".32" />
          <stop offset="1" stop-color="#8bc7ff" stop-opacity="0" />
        </radialGradient>
        <linearGradient id="silk">
          <stop stop-color="#54a9ff" />
          <stop offset=".36" stop-color="#369af4" stop-opacity=".13" />
          <stop offset=".58" stop-color="#308df0" stop-opacity=".13" />
          <stop offset="1" stop-color="#408af5" />
        </linearGradient>
      </defs>
      <ellipse cx="340" cy="101" rx="251" ry="105" fill="url(#aura)" />
      <g transform="translate(340 102)" fill="none" stroke="url(#silk)" stroke-width=".78">
        <ellipse v-for="(_, i) in 36" :key="i" :rx="113 - i * .68" :ry="18 + i * .58"
                 :transform="'rotate(' + (i * 2.1 - 51) + ')'" :opacity=".15 + i * .008" />
      </g>
      <AstraLogo x="309" y="67" :size="62" />
      <path fill="#3c8cf2" d="M419 43q0 8 7 8-7 0-7 8 0-8-7-8 7 0 7-8M231 114q0 6 6 6-6 0-6 6 0-6-6-6 6 0 6-6" />
    </svg>
    <h1>{{ profile.name }}，今天想先处理什么？</h1>
    <template v-if="agent">
      <div class="dock">
        <MessageComposer ref="composer" :rlzy-id="profile.rlzy_id" :client-id="clientId" :send="send"
                         run-state="IDLE" :locked-scene="!!session" :scene-id="agentId" :scene-name="agent.name" :agents="profile.agents"
                         @scene="emit('scene', $event)" />
      </div>
      <div class="suggestions">
        <button v-for="(prompt, i) in suggestions(agent)" :key="prompt" @click="composer.suggest(prompt)">
          <AstraIcon :name="['bars', 'search', 'layers'][i]" :size="15" />{{ prompt }}
        </button>
      </div>
    </template>
    <p v-else class="section-note">当前身份没有可用场景。</p>
  </section>
</template>
