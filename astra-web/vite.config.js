import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'ASTRA_')
  return {
    plugins: [vue()],
    server: {
      proxy: { '/api/v1': env.ASTRA_API_TARGET || 'http://127.0.0.1:8080' },
    },
  }
})
