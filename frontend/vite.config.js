import { defineConfig, loadEnv } from 'vite'
import tailwindcss from '@tailwindcss/vite'

export default defineConfig(({ mode }) => {
  const { API_PROXY_TARGET = 'http://localhost:8080' } = loadEnv(mode, process.cwd(), 'API_PROXY_')
  const proxy = {
    '/api': { target: API_PROXY_TARGET },
    '/ws': { target: API_PROXY_TARGET, ws: true },
  }
  return { plugins: [tailwindcss()], server: { proxy }, preview: { proxy } }
})
