import { defineConfig } from 'vitest/config'

/** Модульные проверки не запускают браузер и не используют адрес рабочего приложения. */
export default defineConfig({
  esbuild: { sourcemap: true },
  test: {
    environment: 'jsdom',
    include: ['src/**/*.test.{ts,tsx}'],
    fileParallelism: false,
    maxWorkers: 1,
    coverage: {
      provider: 'v8',
      // Явная маска включает и те исходники, которых не коснулся ни один тест.
      include: ['src/**/*.{ts,tsx}'],
      exclude: ['src/**/*.test.{ts,tsx}', 'src/**/*.d.ts'],
      reporter: ['text', 'lcovonly', 'html', 'json-summary'],
      reportsDirectory: 'coverage',
    },
  },
})
