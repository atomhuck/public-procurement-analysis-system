import { test, expect, type Locator } from '@playwright/test'

// Повторяем после обеих фаз monitor21. Сохранённые отметки и список избранного не меняем.
async function enter(link: Locator) {
  await link.focus()
  await expect(link).toBeFocused()
  await link.press('Enter')
}

for (const width of [390, 1366])
  for (const reducedMotion of ['reduce', 'no-preference'] as const)
    test('Из сообщения и обратно ' + width + ' ' + reducedMotion, async ({ page, baseURL }) => {
      test.skip(baseURL !== 'http://127.0.0.1:18081')
      await page.emulateMedia({ reducedMotion })
      await page.setViewportSize({ width, height: 800 })
      await page.goto('/notifications')
      const message = page.locator('article a').first()
      await enter(message)
      const event = page.getByText('Посмотреть событие')
      await expect(event).toBeVisible()
      const detail = page.url()
      await enter(event)
      const comparison = page.locator('.pair')
      await expect(comparison.locator('section > h2')).toHaveText(['Было', 'Стало'])
      const change = page.url()
      await enter(comparison.getByText(/Открыть редакцию/).last())
      // Сравнение тоже содержит .facts. Дожидаемся смены маршрута и размонтирования обеих колонок.
      await expect(page).toHaveURL(/\/positions\/\d+$/)
      await expect(comparison).toHaveCount(0)
      const facts = page.locator('.facts').first()
      await expect(facts).toContainText('ИКЗ')
      await expect(facts.getByText('Карточка ЕИС', { exact: false })).toHaveAttribute('href', /^https:/)
      const position = page.url()
      await enter(facts.locator('a[href^="/customers/"]'))
      await expect(page).toHaveURL(/\/customers\/\d+$/)
      await expect(page.getByRole('heading', { name: 'Заказчик', exact: true })).toBeVisible()
      await expect(page.locator('article h2')).toBeVisible()
      const customer = page.url()
      if (width < 1024) await enter(page.getByRole('button', { name: 'Меню' }))
      await enter(page.locator('nav a[href="/favorites"]:visible'))
      await expect(page).toHaveURL('/favorites')
      await enter(page.locator('article a[href^="/positions/"]').first())
      await expect(page).toHaveURL(/\/positions\/\d+$/)
      await expect(facts).toContainText('ИКЗ')
      const back = page.locator('.back')
      await enter(back)
      await expect(page).toHaveURL('/favorites')
      // В раздел избранного пришли из общей навигации. Возвращаемся через историю браузера.
      await page.goBack()
      await expect(page).toHaveURL(customer)
      for (const url of [position, change, detail, baseURL + '/notifications']) {
        await enter(back)
        await expect(page).toHaveURL(url)
      }
      await expect(message).toBeVisible()
    })
