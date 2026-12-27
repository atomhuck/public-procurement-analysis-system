import { test, expect } from '@playwright/test'

// Измеряем переход от навигации до строки и отрисованной сводки, включая загрузку JS.
test('Каталог из 1000 строк', async ({ page, baseURL }) => {
  await page.setViewportSize({ width: 1366, height: 900 })
  expect(baseURL).toBe('http://127.0.0.1:18083')
  const times: number[] = []
  for (let i = -1; i < 20; i++) {
    const start = performance.now()
    await page.goto('/?year=2027&sort=amountDesc&page=' + (i % 2 === 1 ? 2 : 1))
    await page.locator('.strong').first().waitFor()
    await expect(page.locator('.metrics strong').first()).toHaveText(/1\s?000/)
    await page.evaluate(
      () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))),
    )
    const ms = Math.round(performance.now() - start)
    if (i < 0) console.log('CATALOG first ms', ms)
    else times.push(ms)
  }
  times.sort((a, b) => a - b)
  console.log('CATALOG ms', JSON.stringify(times), 'p95', times[18], 'max', times[19])
  expect(times[18]).toBeLessThanOrEqual(2000)
})
