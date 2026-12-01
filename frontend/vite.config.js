import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// dev 与 preview 共用同一套代理：/api 走 HTTP，/ws 走 WebSocket
function createProxy() {
  const target = process.env.VITE_API_TARGET || 'http://localhost:8081'
  return {
    '/api': {
      target,
      changeOrigin: true
    },
    // WebSocket 实时诊断：ws:true 才会把 Upgrade 头转发给后端
    '/ws': {
      target,
      ws: true,
      changeOrigin: true
    }
  }
}

export default defineConfig({
  plugins: [vue()],
  server: {
    host: true,
    port: 5173,
    proxy: createProxy()
  },
  // 生产构建用 npm run preview 做 Lighthouse 测试，同样需要代理才能取到数据
  preview: {
    host: true,
    port: 4173,
    proxy: createProxy()
  },
  build: {
    rollupOptions: {
      output: {
        // 把更新频率低的三方库拆成稳定 chunk：业务代码发版时这些文件 hash 不变，
        // 回访用户可继续命中浏览器缓存，同时不破坏其它路由的懒加载。
        manualChunks(id) {
          if (!id.includes('node_modules')) return
          if (id.includes('echarts') || id.includes('zrender')) return 'echarts'
          if (id.includes('element-plus')) return 'element-plus'
          if (id.includes('/vue/') || id.includes('vue-router') || id.includes('/@vue/')) return 'vue'
        }
      }
    }
  }
})
