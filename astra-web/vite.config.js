import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'ASTRA_')
  return {
    plugins: [vue()],
    build: {
      rolldownOptions: {
        output: {
          codeSplitting: {
            groups: [
              { name: 'canvas', test: /node_modules\/zrender\// },
              { name: 'chart-types', test: /echarts\/lib\/chart\// },
            ],
          },
        },
      },
    },
    server: {
      proxy: { '/api/v1': env.ASTRA_API_TARGET || 'http://127.0.0.1:8080' },
    },
  }
})
