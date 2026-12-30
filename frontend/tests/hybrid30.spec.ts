import { test, expect } from '@playwright/test'

const targets = [
  'Корректировка существующей схемы теплоснабжения',
  'Обновление электронной модели системы теплоснабжения',
  'Перспективное развитие теплоснабжения муниципального района',
  'Разработка комплексной программы развития коммунальной инфраструктуры',
  'Ремонт теплотрассы',
  'Поставка тепловой энергии',
]

test('S · профиль, шесть мест, вклады и ограничения на телефоне', async ({ page, baseURL }) => {
  expect(baseURL).toBe('http://127.0.0.1:18300')
  await page.route('**/*', route =>
    new URL(route.request().url()).origin === baseURL ? route.continue() : route.abort())
  await page.setViewportSize({ width: 320, height: 760 })
  await page.goto('/?profile=schemes')
  await page.getByRole('button', { name: 'По профилю' }).click()
  await page.getByRole('button', { name: 'Пример запроса' }).click()
  const run = async () => {
    const reply = page.waitForResponse(r => r.url().endsWith('/api/v1/search'))
    await page.getByRole('button', { name: 'Найти', exact: true }).click()
    const response = await reply
    expect(response.ok()).toBe(true)
    const result = await response.json()
    expect(result.effectiveMode).toBe('M3')
    expect(result.versions.scoring).toBe('hybrid-1')
    expect(result.versions.preferences).toBe('synthetic-1')
    return result
  }
  const first = await run()
  expect(first.summary.positions).toBe(1000)
  expect(first.summary.total).toBe('1468999.95')
  const ranks = new Map<string, number>()
  const key = first.snapshot
  for (let pageNumber = 1; pageNumber <= 40; pageNumber++) {
    let result = first
    if (pageNumber > 1) {
      const reply = page.waitForResponse(r => r.url().endsWith('/api/v1/search'))
      await page.getByRole('button', { name: 'Далее', exact: true }).click()
      result = await (await reply).json()
      expect(result.snapshot).toBe(key)
      expect(result.page).toBe(pageNumber)
    }
    for (const item of result.items) {
      const total = item.factors.reduce((n: number, f: { contribution: number | null }) => n+(f.contribution ?? 0), 0)
      expect(total).toBe(item.score)
      ranks.set(item.position.title, item.rank)
    }
    if (targets.every(t => ranks.has(t))) break
  }
  const places = targets.map(t => ranks.get(t))
  console.log('S M3', places)
  expect(places.every(p => p !== undefined)).toBe(true)
  expect(places[0]).toBeLessThan(places[5]!)
  await run()
  const second = page.getByRole('button', { name: targets[1] })
  await second.focus()
  await second.press('Enter')
  await expect(second).toHaveAttribute('aria-expanded', 'true')
  await expect(page.getByText('Предпочтительный код не найден')).toBeVisible()
  await page.getByRole('button', { name: targets[0] }).click()
  await expect(page.getByText(/Совпадение с учебным префиксом/)).toBeVisible()
  await expect(page.locator('.breakdown mark').first()).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
  await page.getByText(/Условия отбора/).click()
  await page.getByLabel('ОКПД2', { exact: true }).fill('71.12.1')
  expect((await run()).summary.positions).toBe(1)
  await page.getByRole('button', { name: 'По правилам' }).click()
  await expect(page.locator('.strong').first()).toBeVisible()
  await expect(page.getByRole('link',{ name: 'Создать подписку' })).not.toHaveAttribute('href', /query=|score=/)
})
