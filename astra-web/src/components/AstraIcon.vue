<script setup>
defineProps({ name: { type: String, required: true }, size: { type: Number, default: 18 } })
const paths = {
  panel: 'M5 4h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V6q0-2 2-2M9 4v16',
  edit: 'M12 4H5a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2h13a2 2 0 0 0 2-2v-7M17 4l3 3M10 11l9-9 3 3-9 9-4 1Z',
  search: 'M18 10.5a7.5 7.5 0 1 0-15 0 7.5 7.5 0 1 0 15 0M16 16l5 5',
  check: 'M9 3H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V5q0-2-2-2h-3M9 2h6v4H9zM8 13l3 3 5-6',
  folder: 'M3 7V5q0-1 2-1h5l2 3h7q2 0 2 2v9q0 2-2 2H5q-2 0-2-2V7Zm0 3h18',
  user: 'M16 7a4 4 0 1 1-8 0 4 4 0 1 1 8 0M4 21v-1a8 6 0 0 1 16 0v1',
  team: 'M14 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0M3 20a7 5 0 0 1 14 0M17 4a4 4 0 0 1 0 8M18 15q4 1 4 5',
  office: 'M3 21h18M5 21V4l10-2v19M15 10h5v11M9 7h2M9 11h2M9 15h2',
  case: 'M9 6V3h6v3M3 6h18v14H3zM3 11q9 4 18 0M12 12v3',
  chat: 'M5 4h14q2 0 2 2v10q0 2-2 2H9l-6 4V6q0-2 2-2Z',
  trace: 'M8 5a2.5 2.5 0 1 0-5 0 2.5 2.5 0 1 0 5 0M21 19a2.5 2.5 0 1 0-5 0 2.5 2.5 0 1 0 5 0M8 5h9a3.5 3.5 0 0 1 0 7H7a3.5 3.5 0 0 0 0 7h9',
  down: 'M6 9l6 6 6-6',
  up: 'M12 20V4m-7 7 7-7 7 7',
  plus: 'M5 12h14M12 5v14',
  download: 'M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4',
  upload: 'M12 15V3m-5 5 5-5 5 5M4 15v4q0 2 2 2h12q2 0 2-2v-4',
  sheet: 'M5 2h10l4 4v16H5ZM14 2v6h5M8 12h8M8 16h8M12 12v7',
  eye: 'M2 12Q12-3 22 12Q12 27 2 12M15 12a3 3 0 1 0-6 0 3 3 0 1 0 6 0',
  copy: 'M9 8h11v13H9zM5 16H3V3h11v2',
  ok: 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0M8 12l3 3 5-6',
  close: 'M5 5l14 14M5 19 19 5',
  file: 'M5 2h10l4 4v16H5ZM14 2v6h5M8 12h8M8 16h5',
  lock: 'M5 10h14v11H5zM8 10V7a4 4 0 0 1 8 0v3M12 14v3',
  gear: 'M10 3h4l1 2 2 1 2-.3 2 3-1.5 2v2l1.5 2-2 3-2-.3-2 1-1 2h-4l-1-2-2-1-2 .3-2-3 1.5-2v-2L3 9l2-3 2 .3 2-1zM15.5 12a3.5 3.5 0 1 0-7 0 3.5 3.5 0 1 0 7 0',
  bars: 'M4 20v-6M10 20V4M16 20V9M22 20V3',
  layers: 'M2 7l10-5 10 5-10 5zM2 12l10 5 10-5M2 17l10 5 10-5',
}
</script>

<template>
  <svg :width="size" :height="size" viewBox="0 0 24 24" fill="none" stroke="currentColor"
       stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <path :d="paths[name]" />
  </svg>
</template>
