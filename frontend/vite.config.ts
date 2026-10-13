import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  // 开发和构建预览都使用同源 /api；目标地址仅用于 Node 代理，不进入浏览器构建产物。
  const proxy = {
    '/api': { target: env.HZ_API_TARGET || 'http://127.0.0.1:8080', changeOrigin: true },
  }
  return {
    plugins: [vue()],
    server: { host: '127.0.0.1', port: 5173, strictPort: true, proxy },
    preview: { host: '127.0.0.1', port: 4173, strictPort: true, proxy },
  }
})
