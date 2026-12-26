import { test, expect } from '@playwright/test'
test('Повтор чтения без сброса адреса и перезагрузки', async ({ page }) => {
  await page.route('**/api/v1/catalog*', (r) => r.fulfill({ status: 503, json: { message: 'Задержка' } }), {
    times: 1,
  })
  await page.goto('/?year=2027')
  await expect(page.locator('nav a')).toHaveCount(7)
  await page.evaluate(() => (document.body.dataset.keep = 'yes'))
  await page.getByText('Повторить', { exact: true }).click()
  await expect(page.locator('.metrics')).toBeVisible()
  await expect(page.locator('body')).toHaveAttribute('data-keep', 'yes')
  await expect(page).toHaveURL(/year=2027/)
})
