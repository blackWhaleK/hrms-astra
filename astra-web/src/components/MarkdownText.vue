<script setup>
import { safeMarkdown } from '../markdown.js'
defineProps({ text: { type: String, required: true } })
</script>

<template>
  <div class="markdown" v-html="safeMarkdown(text)"></div>
</template>
