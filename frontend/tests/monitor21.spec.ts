import { test, expect } from '@playwright/test'

test('Значок не загружает входящие и использует ответ списка', async ({ page }) => {
  const reads: string[] = []
  page.on('request', (r) => {
    if (r.url().includes('/api/v1/notifications')) reads.push(new URL(r.url()).pathname)
  })
  await page.goto('/?q=тепл')
  await expect(page.locator('.metrics')).toBeVisible()
  await expect.poll(() => reads.length).toBe(1)
  expect(reads[0]).toMatch(/unread-count$/)
  await page.evaluate(() => {
    for (let i = 0; i < 3; i++) document.dispatchEvent(new Event('visibilitychange'))
  })
  await expect.poll(() => reads.length).toBe(2)
  await page.locator('header a[href="/notifications"]').click()
  await expect(page.getByText(/Непрочитанные · \d+/)).toBeVisible()
  expect(reads.length).toBe(3)
  expect(reads[2]).toMatch(/notifications$/)
})

test('Уточнение заказчика, потеря ответа, конфликт и жизненный цикл правила', async ({
  page,
  baseURL,
  context,
}) => {
  test.skip(baseURL !== 'http://127.0.0.1:18081' || process.env.UI_PHASE !== 'baseline')
  const keys: string[] = []
  let preview: unknown
  await page.route('**/api/v1/subscriptions/preview', async (r) => {
    preview = r.request().postDataJSON()
    await r.continue()
  })
  await page.route('**/api/v1/subscriptions', async (r) => {
    if (r.request().method() !== 'POST') return r.continue()
    expect(r.request().postDataJSON()).toEqual(preview)
    keys.push(r.request().headers()['idempotency-key'])
    if (keys.length === 1) {
      expect((await r.fetch()).ok()).toBeTruthy()
      return r.abort()
    }
    return r.continue()
  })
  await page.route('**/api/v1/customers?*', (r) =>
    r.fulfill({
      json: {
        items: [
          { customerName: 'Тест', id: '2', kpp: '22' },
          { customerName: 'Тест', id: '1', kpp: '11' },
        ],
        page: 1,
        hasNext: false,
      },
    }),
  )
  await page.goto('/subscriptions?new=1&customer=Тест&inn=6100000001&sort=dateDesc&page=3')
  await page.getByLabel('Название подписки').fill('Контрольная')
  const save = page.getByText('Сохранить', { exact: true })
  await expect(page.getByText('Предпросмотр', { exact: true })).toBeDisabled()
  await page.getByLabel('Выберите организацию').selectOption('1')
  await expect(save).toBeDisabled()
  await page.getByText('Предпросмотр', { exact: true }).click()
  await expect(save).toBeEnabled()
  expect(preview).toMatchObject({ notifyDuringInitialLoad: false })
  const duringLoad = page.getByRole('switch', { name: 'Уведомлять при первичном сборе' })
  await expect(duringLoad).not.toBeChecked()
  await duringLoad.press('Space')
  await expect(duringLoad).toBeChecked()
  await expect(save).toBeDisabled()
  await page.getByText('Предпросмотр', { exact: true }).click()
  await expect(save).toBeEnabled()
  expect(preview).toMatchObject({ notifyDuringInitialLoad: true })
  expect((preview as any).conditions).toEqual({ customerId: '1' })
  await save.click()
  await expect(page.locator('form [role=alert]')).toBeVisible()
  await save.click()
  await expect(page.getByText('Подписка создана')).toHaveCount(1)
  expect(keys[0]).toBeTruthy()
  expect(keys).toEqual([keys[0], keys[0]])
  const row = page.locator('article').filter({ hasText: 'Контрольная' })
  await expect(row).toHaveCount(1)
  await expect(row).toContainText('Уведомления при первичном сборе · Включены')
  await row.getByText('Изменить').click()
  await expect(duringLoad).toBeChecked()
  const other = await context.newPage()
  await other.goto('/subscriptions')
  await other.locator('article').filter({ hasText: 'Контрольная' }).getByText('Приостановить').click()
  await expect(other.getByText('Возобновить')).toBeVisible()
  await other.close()
  await page.getByLabel('Название подписки').fill('Не перезаписать')
  await page.getByText('Предпросмотр', { exact: true }).click()
  await save.click()
  await expect(page.locator('form [role=alert]')).toContainText('изменились')
  await page.getByText('Загрузить актуальную версию').click()
  await expect(page.getByLabel('Название подписки')).toHaveValue('Контрольная')
  await expect(duringLoad).toBeChecked()
  await page.getByText('Закрыть', { exact: true }).click()
  await row.getByText('Возобновить').click()
  await expect(row.getByText('Приостановить')).toBeVisible()
  await expect(row).toContainText('Уведомления при первичном сборе · Включены')
  await row.getByText('Изменить').click()
  await duringLoad.uncheck()
  await page.getByText('Предпросмотр', { exact: true }).click()
  await save.click()
  await expect(row).toContainText('Уведомления при первичном сборе · Выключены')
  page.once('dialog', (d) => d.accept())
  await row.getByText('Удалить').click()
  await expect(row).toHaveCount(0)
})

test('Переход из сообщения, чтение и закладка', async ({ page, baseURL }) => {
  test.skip(baseURL !== 'http://127.0.0.1:18081' || process.env.UI_PHASE !== 'revision')
  await page.goto('/notifications')
  await expect(page.locator('article')).toHaveCount(2)
  await page.locator('article a').first().click()
  await page.getByText('Посмотреть событие').click()
  await expect(page.getByText('Было', { exact: true })).toBeVisible()
  await page.getByText(/Вернуться/).click()
  await page.getByRole('button', { name: /Отметить/ }).click()
  await expect(page.locator('#status')).toBeVisible()
  await page.goto('/favorites')
  await page.getByText('Убрать из избранного').first().click()
  await expect(page.getByText(/Откройте позицию/)).toBeVisible()
  await page.goto('/positions/1')
  await page.getByText('В избранное', { exact: true }).click()
  await expect(page.getByText('Убрать из избранного')).toBeVisible()
})
