import { test, expect } from '@playwright/test'

// Используем настоящие письма demo, подменяя только результат внешней доставки.
test('Последняя попытка MAX в списке и карточке', async ({ page }) => {
  const origin = 'http://127.0.0.1:18081'
  for (const [status, text] of [
    ['failed', 'Ошибка отправки'],
    ['uncertain', 'Доставка не подтверждена'],
    ['simulated', 'Пробный запуск без отправки'],
  ]) {
    await page.route(origin + '/api/v1/notifications**', async route => {
      const response = await route.fetch()
      const json = await response.json()
      for (const message of json.items ?? [json]) message.maxStatus = status
      await route.fulfill({ response, json })
    })
    await page.goto(origin + '/notifications')
    await expect(page.getByText('MAX · ' + text)).toHaveCount(2)
    await page.locator('article a').first().click()
    await expect(page.getByRole('heading', { name: 'Макет MAX' })).toBeVisible()
    await expect(page.getByText('MAX · ' + text)).toBeVisible()
    await expect(page.getByText('Открыть позицию')).toBeVisible()
    await page.unrouteAll({ behavior: 'wait' })
  }
})
