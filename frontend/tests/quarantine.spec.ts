import { test, expect } from '@playwright/test'

// Тесты с отметкой выполняются только на выделенном QA-стенде с копией журнала.
for (const width of [320, 390, 1366]) {
  test('Карантин, поиск и отсутствие горизонтальной прокрутки ' + width, async ({ page }) => {
    await page.setViewportSize({ width, height: 800 })
    await page.goto('/quarantine')
    await expect(page.getByRole('heading', { name: 'Карантин', exact: true })).toBeVisible()
    const first = page.locator('.q-case').first()
    if (await first.count()) {
      const number = (await first.locator('h2').innerText()).replace(/[^0-9]/g, '')
      await page.getByLabel('Номер плана').fill(number)
      await page.getByRole('button', { name: 'Применить' }).click()
      await expect(first.locator('h2')).toContainText(number)
      if (process.env.PILOT_PORT === '18139') {
        const button = first.getByRole('button')
        const before = await button.getAttribute('aria-pressed')
        await button.click()
        await expect(button).toHaveAttribute('aria-pressed', String(before !== 'true'))
        await button.click()
        await expect(button).toHaveAttribute('aria-pressed', String(before === 'true'))
      }
    }
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
  })
}
