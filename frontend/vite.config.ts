import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 四期 4a 起前端所有控制台接口统一只走主工程 /agent-api（8081）：
//   - 控制台登录/用户管理/审计：/api/console/**
//   - 登录测试台业务代理：/api/console/auth/**（主工程转发 auth-service 8082，业务 token 放 X-LoginLab-Token）
// 原先的 /auth-api 直连代理已移除，避免绕过主工程的控制台鉴权与审计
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
    },
  },
})
