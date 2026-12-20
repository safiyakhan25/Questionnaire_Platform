import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import path from 'path'
import { defineConfig } from 'vite'

// https://vite.dev/config/
export default defineConfig({
  plugins: [react(), tailwindcss()],
  // host: true binds all interfaces (0.0.0.0 + ::) instead of Vite's IPv6-loopback-only default,
  // which is required for the dev server to be reachable from outside a Docker container and also
  // fixes 127.0.0.1 clients being unable to reach a Vite instance that was only listening on [::1].
  server: {
    host: true,
  },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
  test: {
    globals: true,
    environment: 'jsdom',
    setupFiles: './src/test-setup.js',
    restoreMocks: true,
    exclude: ['**/node_modules/**', 'e2e/**'],
  },
})
