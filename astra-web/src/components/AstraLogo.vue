<script setup>
import { useId } from 'vue'

defineProps({ size: { type: Number, default: 29 } })
const gradient = useId()
</script>

<template>
  <svg :width="size" :height="size" viewBox="0 0 36 36" aria-hidden="true">
    <defs>
      <linearGradient :id="gradient" x2="1" y2="1">
        <stop stop-color="#5dc4ff" />
        <stop offset=".5" stop-color="#3288f6" />
        <stop offset="1" stop-color="#154fc8" />
      </linearGradient>
    </defs>
    <path :fill="'url(#' + gradient + ')'" d="M2 31 15.9 4.7Q18 1 20.1 4.7L34 31h-7.8L18 13.6 9.7 31Z" />
    <path fill="#328bfa" d="M18 19Q19 26 25 27Q19 28 18 35Q17 28 11 27Q17 26 18 19" />
  </svg>
</template>
