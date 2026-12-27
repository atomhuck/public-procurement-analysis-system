import { test, expect } from '@playwright/test'

// Реальный таймер. Проверяем только чтение, чтобы не менять пользовательские данные копии.
test('Видимый каталог получает новый ответ и сохраняет черновик', async ({ page, baseURL }) => {
  test.skip(baseURL !== 'http://127.0.0.1:18128')
  const reads: number[] = []
  page.on('response', (response) => {
    if (new URL(response.url()).pathname === '/api/v1/catalog') reads.push(response.status())
  })
  await page.goto('/?q=тепл')
  await expect(page.locator('.metrics')).toBeVisible()
  const draft = page.getByRole('searchbox', { name: 'Предмет закупки' })
  await draft.fill('черновик')
  await expect.poll(() => reads, { timeout: 42000 }).toEqual([200, 200])
  await expect(draft).toHaveValue('черновик')
  await expect(draft).toBeFocused()
  await expect(page.locator('.metrics')).toBeVisible()
  await expect(page.getByRole('alert')).toHaveCount(0)
})
