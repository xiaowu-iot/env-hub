import { fileURLToPath, URL } from 'node:url'
import { defineConfig, loadEnv, type ProxyOptions } from 'vite'
import vue from '@vitejs/plugin-vue'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

// 后端接口前缀：开发时全部代理到后端（含接口文档，开放接口页的「接口文档」页签要读）
const BACKEND_PREFIXES = ['/api', '/ws', '/open', '/mcp', '/v3/api-docs', '/swagger-ui']

/**
 * 代理到后端。去掉 Origin 头：经代理后对后端来说就是同源请求，
 * 不用为了开发机的端口、局域网地址去改后端的跨域白名单（WebSocket 握手同理）。
 */
function proxyTo(target: string): ProxyOptions {
  return {
    target,
    changeOrigin: true,
    ws: true,
    configure: (proxy) => {
      proxy.on('proxyReq', (req) => req.removeHeader('origin'))
      proxy.on('proxyReqWs', (req) => req.removeHeader('origin'))
    },
  }
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  const backend = env.VITE_BACKEND || 'http://localhost:8087'
  return {
    // 相对路径：打进 jar 后可以挂在任意上下文路径下（路由全部是一级路径，见 README）
    base: './',
    plugins: [
      vue(),
      // Element Plus 按需引入组件；样式统一在 main.ts 里全量引入，避免按需样式和暗色变量顺序问题
      Components({
        resolvers: [ElementPlusResolver({ importStyle: false })],
        dts: 'src/components.d.ts',
      }),
    ],
    resolve: {
      alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
    },
    server: {
      port: 5173,
      proxy: Object.fromEntries(BACKEND_PREFIXES.map((prefix) => [prefix, proxyTo(backend)])),
    },
    build: {
      outDir: 'dist',
      chunkSizeWarningLimit: 1500,
      rollupOptions: {
        output: {
          manualChunks(id: string) {
            // 样式不参与分块：main.ts 里引的 leaflet.css 如果被分进 map 块，首页就会提前加载整个地图库
            if (!id.includes('node_modules') || id.endsWith('.css')) return undefined
            if (id.includes('echarts') || id.includes('zrender')) return 'echarts'
            if (id.includes('leaflet')) return 'map'
            if (id.includes('element-plus') || id.includes('@element-plus')) return 'element-plus'
            return 'vendor'
          },
        },
      },
    },
  }
})
