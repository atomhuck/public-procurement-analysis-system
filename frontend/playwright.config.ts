import { defineConfig } from '@playwright/test'

// Тесты обращаются только к локальным портам изолированных проектов.
export default defineConfig({
  workers: 1,
  timeout: 60000,
  use: {
    baseURL: 'http://127.0.0.1:' + (process.env.PILOT_PORT || '18080'),
    launchOptions: { executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH },
  },
})
