import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 代理前缀必须分开，避免两个系统的 /api/admin/unlock 撞名：
//   /agent-api -> 主工程 8081（/api/health、/api/tasks、/api/admin/unlock、/api/tasks/{id}/resume）
//   /auth-api  -> auth-service 8082（/api/auth/*、/api/admin/expire-token）
// 注意：auth 的 /api/admin/unlock 前端不调用，解锁统一走主工程的 /agent-api/api/admin/unlock
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    strictPort: true,
    proxy: {
      '/agent-api': {
        target: 'http://localhost:8081',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/agent-api/, ''),
      },
      '/auth-api': {
        target: 'http://localhost:8082',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/auth-api/, ''),
      },
    },
  },
})
