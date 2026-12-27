import { test, expect } from '@playwright/test'
test('Черновик, метка и возврат к позиции', async ({ page }) => {
  await page.setViewportSize({ width: 1366, height: 900 })
  await page.goto('/?year=2027&planYear=2026&sort=dateDesc')
  await page.getByLabel('Предмет закупки').fill('черновик')
  await page.getByRole('button', { name: /Убрать.*Год плана/ }).click()
  await expect(page.getByLabel('Предмет закупки')).toHaveValue('черновик')
  await expect(page).toHaveURL(/year=2027/)
  const row = page.locator('.strong').first()
  await row.click()
  await page.getByText('← Вернуться').click()
  await expect(row).toBeFocused()
})
test('Пустая страница сохраняет путь к началу', async ({ page }) => {
  await page.goto('/?page=999999')
  await page.getByText('К первой странице').click()
  await expect(page.locator('.strong').first()).toBeVisible()
})

// Сначала запускаем медленный GET, затем меняем отбор до получения старой страницы.
test('Ответ предыдущего поиска не подменяет следующий', async ({ page }) => {
  let release!: () => void
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  await page.route('**/api/v1/catalog?q=slow', async (route) => {
    await gate
    await route.fulfill({ status: 503, json: { message: 'Старый ответ' } })
  })
  const old = page.waitForRequest('**/api/v1/catalog?q=slow')
  await page.goto('/?q=slow')
  await old
  await page.getByLabel('Предмет закупки', { exact: true }).fill('георадар')
  await page.getByRole('button', { name: 'Найти', exact: true }).click()
  await expect(page.locator('.metrics')).toBeVisible()
  release()
  await expect(page.locator('.strong').first()).toContainText('георадар')
  await expect(page.getByText('Старый ответ')).toHaveCount(0)
})

test('Вторая страница, исчезнувшая строка и сброс поиска', async ({ page }) => {
  await page.goto('/?q=тепл&page=2')
  await page.locator('.strong').first().click()
  await page.locator('.back').waitFor()
  // Имитируем новую редакцию только для восстановления фокуса.
  await page.route(
    '**/api/v1/catalog*',
    async (route) => {
      const response = await route.fetch()
      const json = await response.json()
      json.items.shift()
      await route.fulfill({ response, json })
    },
    { times: 1 },
  )
  await page.locator('.back').click()
  await expect(page.getByText('Позиция больше не входит в отбор.')).toBeVisible()
  await expect(page).toHaveURL(/page=2/)
  await page.getByLabel('Предмет закупки', { exact: true }).clear()
  await page.locator('#lookup button').click()
  await expect(page.locator('.metrics strong').first()).toHaveText(/100\s?000/)
  await expect(page).not.toHaveURL(/page=2/)
})
