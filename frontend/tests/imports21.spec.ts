import { test, expect } from '@playwright/test'

test('Архив и границы страниц J', async ({ page, request }) => {
  const prefix = '/api/v1/imports/1/'
  const summary = await request.get(prefix + 'summary')
  expect((await summary.body()).length).toBeLessThan(32768)
  for (const [tab, last] of [
    ['documents', 200],
    ['receipts', 400],
  ] as const) {
    for (const n of [1, 2, last, last + 1]) {
      const r = await (await request.get(prefix + tab + '?page=' + n)).json()
      expect(r.items.length).toBe(n > last ? 0 : 25)
      expect(r.hasNext).toBe(n < last)
    }
  }
  await page.goto('/imports/1?tab=documents&page=200')
  await expect(page.locator('[data-entry]')).toHaveCount(25)
  await page.getByText('Квитанции', { exact: true }).click()
  await expect(page).toHaveURL(/receipts&page=1/)
  await page.getByText('Далее').click()
  const refresh = page.getByText('Обновить список')
  await refresh.click()
  await expect(refresh).toBeFocused()
  await expect(page).toHaveURL(/receipts&page=2/)
})

test('Опрос ждёт ответа, видимости и ручного повтора', async ({ page }) => {
  await page.clock.install()
  let calls = 0,
    details = 0
  await page.route('**/imports/1/documents*', (route) => {
    details++
    return route.continue()
  })
  await page.route('**/imports/1/summary', async (route) => {
    const n = ++calls
    if (n === 4) return route.fulfill({ status: 503, json: { message: 'Ошибка связи' } })
    const json = await (await route.fetch()).json()
    json.pending = n < 5 ? 1 : 0
    json.source.blocked = true
    json.registry =
      n === 5
        ? []
        : json.registry.slice(0, 2).map((g: any) => ({
            ...g,
            found: n === 1 ? 0 : 62,
            expected: null,
            minimum: 4901,
            warning: 'Расхождение',
          }))
    json.scopes = [
      { planYear: 2026, complete: false, quarantined: 1, reason: 'Проверка' },
      { planYear: 2027, complete: true, found: 0, reason: 'Пустой год' },
    ]
    await route.fulfill({ json })
  })
  await page.goto('/imports/1?tab=documents&page=1')
  await expect(page.getByText(/не менее 4901/).first()).toBeVisible()
  await expect(page.getByText(/Сбор остановлен/)).toBeVisible()
  await expect(page.locator('[data-entry]')).toHaveCount(25)
  await page.clock.fastForward(10100)
  await expect(page.getByText(/Уникальных планов 62/)).toHaveCount(2)
  async function visible(hidden: boolean) {
    await page.evaluate((h) => {
      Object.defineProperty(document, 'hidden', { value: h, configurable: true })
      document.dispatchEvent(new Event('visibilitychange'))
    }, hidden)
  }
  await visible(true)
  await page.clock.fastForward(35000)
  expect(calls).toBe(2)
  await visible(false)
  await expect.poll(() => calls).toBe(3)
  await page.waitForLoadState('networkidle')
  await page.clock.fastForward(10100)
  await expect(page.getByText(/Повторить/)).toBeVisible()
  await page.clock.fastForward(35000)
  expect(calls).toBe(4)
  await page.getByText(/Повторить/).click()
  await expect(page.getByText(/Нет сведений о проходах/)).toBeVisible()
  await page.clock.fastForward(35000)
  expect(calls).toBe(5)
  expect(details).toBe(1)
})

test('Долгая сводка не допускает параллельного опроса', async ({ page }) => {
  await page.clock.install()
  let calls = 0
  let release!: () => void
  const pause = new Promise<void>((resolve) => {
    release = resolve
  })
  await page.route('**/imports/1/summary', async (route) => {
    const n = ++calls
    const response = await route.fetch()
    const json = await response.json()
    json.pending = n < 3 ? 1 : 0
    if (n === 2) await pause
    json.note = 'Снимок ' + n
    await route.fulfill({ json })
  })
  await page.goto('/imports/1')
  await expect(page.getByText('Снимок 1')).toBeVisible()
  await page.clock.fastForward(11000)
  await expect.poll(() => calls).toBe(2)
  await page.clock.fastForward(35000)
  expect(calls).toBe(2)
  release()
  await expect(page.getByText('Снимок 2')).toBeVisible()
  await page.clock.fastForward(11000)
  await expect(page.getByText('Снимок 3')).toBeVisible()
  await page.clock.fastForward(35000)
  expect(calls).toBe(3)
})

test('Прогноз относится к формам и исчезает при блокировке', async ({ page }) => {
  let blocked = false
  await page.route('**/imports/1/summary', async (route) => {
    const json = await (await route.fetch()).json()
    json.status = 'running'
    json.source.blocked = blocked
    json.estimates = [{ planYear: 2026, remaining: 105, intervalSeconds: 90, remainingSeconds: 9450 }]
    await route.fulfill({ json })
  })
  await page.goto('/imports/1')
  await expect(page.getByText(/2 ч 37 мин/)).toBeVisible()
  blocked = true
  await page.reload()
  await expect(page.getByText(/Сбор остановлен/)).toBeVisible()
  await expect(page.getByText(/2 ч 37 мин/)).toHaveCount(0)
})
