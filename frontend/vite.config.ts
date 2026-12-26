import { defineConfig } from 'vite'

// Статика обслуживается с того же узла, что и /api/v1.
export default defineConfig({ build: { sourcemap: false } })
