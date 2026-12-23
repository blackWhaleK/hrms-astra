<script setup>
import { computed, ref } from 'vue'

const props = defineProps({
  card: { type: Object, required: true },
  answer: Function,
  busy: Boolean,
})
const choices = ref(props.card.questions.map(() => ({ indices: [], custom: '' })))
const labels = { APPROVED: '已回答', CONSUMED: '已回答', EXPIRED: '已过期', REJECTED: '已跳过' }
const error = ref('')
const answers = computed(() => props.card.questions.map((question, index) => {
  const { indices, custom } = choices.value[index]
  const selected = indices.filter(i => i >= 0).map(i => question.options[i])
  const answer = { id: question.id, selected }
  if (indices.includes(-1)) answer.customText = custom.trim()
  return answer
}))
const complete = computed(() => answers.value.every(item =>
  item.customText !== '' && (item.selected.length || item.customText)))

function summary(id) {
  const reply = props.card.response?.answers?.find(item => item.id === id)
  return [...(reply?.selected ?? []), reply?.customText].filter(Boolean).join('、')
}

function choose(index, option, checked) {
  const choice = choices.value[index]
  if (!props.card.questions[index].multiSelect) choice.indices = [option]
  else if (checked) choice.indices.push(option)
  else choice.indices = choice.indices.filter(i => i !== option)
}

async function submit(skip) {
  if (props.busy || (!skip && !complete.value)) return
  error.value = ''
  try {
    await props.answer(props.card, skip ? { action: 'SKIP' } : { action: 'ANSWER', answers: answers.value })
  } catch {
    error.value = '未能提交，请确认问题仍待答，并检查答案长度。'
  }
}
</script>

<template>
  <article class="timeline-card question-card">
    <header class="timeline-card-heading">
      <h3>请确认以下问题</h3>
      <span v-if="card.status !== 'PENDING'" class="state-pill">{{ labels[card.status] }}</span>
    </header>
    <form v-if="card.status === 'PENDING'" @submit.prevent="submit(false)">
      <fieldset v-for="(question, i) in card.questions" :key="question.id" :disabled="busy">
        <legend>{{ question.question }} · {{ question.multiSelect ? '多选' : '单选' }}</legend>
        <label v-for="(option, j) in question.options" :key="j">
          <input :type="question.multiSelect ? 'checkbox' : 'radio'" :name="'question-' + i"
                 :checked="choices[i].indices.includes(j)" @change="choose(i, j, $event.target.checked)">
          {{ option }}
        </label>
        <template v-if="question.allowCustom">
          <label>
            <input :type="question.multiSelect ? 'checkbox' : 'radio'" :name="'question-' + i"
                   :checked="choices[i].indices.includes(-1)" @change="choose(i, -1, $event.target.checked)">
            其他（自定义输入）
          </label>
          <input v-if="choices[i].indices.includes(-1)" v-model="choices[i].custom" type="text"
                 :aria-label="question.question + ' 其他'" placeholder="输入你的答案" required>
        </template>
      </fieldset>
      <div class="inline-controls">
        <button class="primary-button" :disabled="busy || !complete">提交回答</button>
        <button type="button" class="secondary-button" :disabled="busy" @click="submit(true)">跳过问题</button>
      </div>
      <p v-if="error" role="alert" class="form-error">{{ error }}</p>
    </form>
    <template v-else>
      <p v-for="question in card.questions" :key="question.id">
        {{ question.question }}
        <strong v-if="summary(question.id)">{{ summary(question.id) }}</strong>
      </p>
      <p v-if="card.response?.freeText" class="plain-text">{{ card.response.freeText }}</p>
    </template>
  </article>
</template>
