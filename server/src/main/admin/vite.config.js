import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue2'
import { adminIconCss } from './build/lucide.mjs'
import { adminMenu } from './src/router/navigation.js'

const icons = 'virtual:admin-icons.css'

export default defineConfig({
  base: '/admin/',
  plugins: [
    vue(),
    {
      name: 'admin-icons',
      resolveId: id => id === icons ? '\0' + icons : null,
      load: id => id === '\0' + icons ? adminIconCss(adminMenu) : null
    }
  ],
  build: {
    outDir: '../resources/static/admin',
    emptyOutDir: true,
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (!id.includes('node_modules')) {
            return
          }
          if (id.includes('element-ui')) {
            return 'element-ui'
          }
        }
      }
    }
  },
  server: {
    port: 5174
  }
})
