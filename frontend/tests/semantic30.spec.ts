import { test, expect } from '@playwright/test'

const title = 'Корректировка существующей схемы теплоснабжения'

test.beforeEach(async ({ baseURL, page }) => {
  expect(baseURL).toBe('http://127.0.0.1:18300')
  await page.route('**/*', route =>
    new URL(route.request().url()).origin === baseURL ? route.continue() : route.abort())
})

test('S · выдача с источником, отдельным запросом и возвратом к правилам', async ({ page }) => {
  await page.setViewportSize({ width: 1366, height: 900 })
  await page.goto('/?q=тепл')
  await expect(page.locator('.strong').first()).toBeVisible()
  const run = page.getByRole('button', { name: 'Найти', exact: true })
  await page.getByRole('button', { name: 'По смыслу' }).click()
  await page.getByRole('button', { name: 'Пример запроса' }).click()
  const response = page.waitForResponse(r => r.url().endsWith('/api/v1/search'))
  await run.click()
  const res = await response
  expect(res.ok()).toBe(true)
  const data = await res.json()
  expect(data.effectiveMode).toBe('M2')
  expect(data.summary.positions).toBeGreaterThanOrEqual(100)
  const sample = data.items.find((item: { position: { title: string } }) => item.position.title === title)
  expect(sample.rank).toBeLessThanOrEqual(10)
  await page.getByRole('button', { name: title }).click()
  await expect(page.getByText('Почему в выдаче', { exact: true })).toBeVisible()
  await expect(page.getByText('ИКЗ ' + sample.position.ikz, { exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: /Карточка ЕИС/ })).toBeVisible()
  await page.getByRole('link', { name: 'Открыть позицию' }).click()
  await expect(page).toHaveURL(/\/positions\/\d+$/)
  await page.goBack()
  await expect(page.getByRole('button', { name: title })).toBeVisible()
  expect(decodeURIComponent(page.url())).not.toContain('актуализация')
  await page.getByRole('button', { name: 'По правилам' }).click()
  await expect(page.getByRole('searchbox', { name: 'Предмет закупки', exact: true })).toHaveValue('тепл')
  await expect(page.locator('.strong').first()).toBeVisible()
})

test('Потеря модели на телефоне сохраняет фильтры и доступ в B0', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 700 })
  await page.route('**/api/v1/search', route => route.fulfill({
    status: 503, json: { message: 'Служба поиска недоступна' },
  }))
  await page.goto('/?planYear=2026')
  await page.getByRole('button', { name: 'По смыслу' }).click()
  await page.getByRole('button', { name: 'Пример запроса' }).click()
  await page.getByRole('button', { name: 'Найти', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('Служба поиска недоступна')
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
  await page.getByRole('button', { name: 'Перейти к правилам' }).click()
  await expect(page.locator('.strong').first()).toBeVisible()
  await expect(page.getByRole('button', { name: /Убрать условие Год плана 2026/ })).toBeVisible()
})

test('S · прогретый поиск со сводкой и полной проверкой порядка', async ({ page }) => {
  test.setTimeout(150_000)
  await page.goto('/')
  await page.getByRole('button', { name: 'По смыслу' }).click()
  await page.getByRole('button', { name: 'Пример запроса' }).click()
  const run = page.getByRole('button', { name: 'Найти', exact: true })
  const times = []
  const hits = page.locator('.hit')
  let snapshot = ''
  let bytes = 0
  for (let i=0; i<=20; i++) {
    const reply = page.waitForResponse(r => r.url().endsWith('/api/v1/search'))
    const start = performance.now()
    await run.click()
    const response = await reply
    expect(response.ok()).toBe(true)
    await expect(hits).toHaveCount(25)
    await expect(page.getByText('Ищем похожие названия…')).toHaveCount(0)
    await expect(page.getByText(/Доступно 1000 из 1000/)).toBeVisible()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    times.push(Math.ceil(performance.now()-start))
    const data = await response.json()
    bytes = (await response.body()).length
    expect(data.effectiveMode).toBe('M2')
    expect(data.summary).toEqual({ positions: 1000, customers: 10, total: '1468999.95', missing: 20 })
    if (!i) snapshot = data.snapshot
    expect(data.snapshot).toBe(snapshot)
  }
  const warm = times.slice(1).sort((a,b) => a-b)
  console.log({ first: times[0], warm, p95: warm[18], bytes })
  expect(warm[18]).toBeLessThanOrEqual(2000)
})

test('Логотип загружается с того же узла при строгой политике безопасности', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/')
  const logo = page.locator('.brand img')
  await expect(logo).toBeVisible()
  await expect(logo).toHaveAttribute('src', /^\/assets\/mark-[\w-]+\.svg$/)
  await expect.poll(() => logo.evaluate((image: HTMLImageElement) => image.naturalWidth)).toBeGreaterThan(0)
})
