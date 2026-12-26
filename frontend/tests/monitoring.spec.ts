import { test, expect } from '@playwright/test'

for (const width of [390, 1366])
  test('Локальный каталог и прямые ссылки ' + width, async ({ page, baseURL }) => {
    const external: string[] = []
    await page.route('**/*', (route) => {
      if (new URL(route.request().url()).origin === baseURL) return route.continue()
      external.push(route.request().url())
      return route.abort()
    })
    await page.setViewportSize({ width, height: 900 })
    await page.goto('/?profile=schemes&year=2027')
    await expect(page.getByRole('heading', { name: 'Каталог позиций' })).toBeVisible()
    await expect(page.locator('.metrics')).toBeVisible()
    await page.getByLabel('Предмет закупки').focus()
    await page.keyboard.press('Tab')
    await expect(page.getByRole('button', { name: 'Найти', exact: true })).toBeFocused()
    if (await page.locator('.strong').count()) {
      await page.getByRole('article').first().getByRole('link').first().click()
      await expect(page.getByText('ИКЗ ', { exact: false }).first()).toBeVisible()
      await page.reload()
      await page.getByText('← Вернуться').click()
      await expect(page).toHaveURL(/profile=schemes&year=2027/)
    }
    for (const path of [
      '/',
      '/customers',
      '/imports',
      '/changes',
      '/subscriptions',
      '/notifications',
      '/favorites',
    ]) {
      await page.goto(path)
      await expect(page.locator('h1')).toBeVisible()
      await expect(page.locator('[role=status]')).toHaveCount(0)
      await expect(page.locator('[role=alert]')).toHaveCount(0)
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
    }
    if (process.env.SCREEN_DIR) {
      await page.goto('/')
      await page.locator('.metrics').waitFor()
      await page.screenshot({ path: process.env.SCREEN_DIR + '/catalog-' + width + '.png' })
    }
    expect(external).toEqual([])
  })

test('Защита, ошибки и журнал', async ({ request }) => {
  for (const url of ['/api/v1/missing', '/assets/missing.js', '/nothing'])
    expect((await request.get(url)).status()).toBe(404)
  expect((await request.get('/api/v1/catalog?year=bad')).status()).toBe(400)
  expect((await request.post('/api/v1/subscriptions', { data: {} })).status()).toBe(403)
  expect((await request.get('/imports/progress')).status()).toBe(200)
  const runs = await (await request.get('/api/v1/imports')).json()
  if (runs.items.length) expect((await request.get('/imports/' + runs.items[0].id)).status()).toBe(200)
})

// Запись разрешаем только на выделенном томе с синтетической парой.
test('Создание наблюдения и закладка', async ({ page, baseURL }) => {
  test.skip(baseURL !== 'http://127.0.0.1:18081' || process.env.UI_PHASE !== 'baseline')
  await page.goto('/?customerId=1')
  await page.getByText('Создать подписку').click()
  await page.getByLabel('Название подписки').fill('Учебный заказчик')
  await page.getByText('Предпросмотр').click()
  await expect(page.getByText('Совпадений · 100')).toBeVisible()
  await page.getByText('Сохранить').click()
  await expect(page.getByText('Приостановить')).toBeVisible()
  await page.goto('/positions/1')
  await page.getByText('В избранное', { exact: true }).click()
  await expect(page.getByText('Убрать из избранного')).toBeVisible()
})

test('Уведомление и история после обновления', async ({ page, baseURL }) => {
  test.skip(baseURL !== 'http://127.0.0.1:18081' || process.env.UI_PHASE !== 'revision')
  await page.goto('/notifications')
  await expect(page.locator('article')).toHaveCount(2)
  await page.locator('article a').first().click()
  await expect(page.getByText(/Пример, отправка выключена/)).toBeVisible()
  const mark = page.getByText('Отметить прочитанным', { exact: true })
  if (await mark.isVisible()) await mark.click()
  await expect(page.getByText('Отметить непрочитанным')).toBeVisible()
  await page.goto('/favorites')
  await expect(page.getByText('Последняя известная позиция')).toBeVisible()
  await page.goto('/changes?type=CHANGED')
  await page.locator('article a').first().click()
  await expect(page.getByText('Было', { exact: true })).toBeVisible()
  await expect(page.getByText('Стало', { exact: true })).toBeVisible()
})
