import { test, expect, type Page } from '@playwright/test'

// Измеряем интерактивную область, включая подпись флажка. Прокрутка внутри панели допустима.
async function bounds(page: Page, key: string) {
  await page.evaluate(() => Promise.allSettled(document.getAnimations().map((a) => a.finished)))
  const result = await page.evaluate(() => {
    const targets = Array.from(
      document.querySelectorAll<HTMLElement>('a,button,input:not([type=checkbox]),select,label.check'),
    ).filter((el) => el.offsetWidth)
    return {
      width: document.documentElement.scrollWidth,
      bad: targets
        .filter((el) => el.offsetWidth < 44 || el.offsetHeight < 44)
        .map((el) => [el.outerHTML.slice(0, 90), el.offsetWidth, el.offsetHeight])
        .slice(0, 4),
    }
  })
  console.log('TARGETS', key, result.width, result.bad.length)
  expect.soft(result.width, key).toBeLessThanOrEqual(page.viewportSize()!.width)
  expect.soft(result.bad, key).toEqual([])
  if (process.env.SCREEN_DIR) await page.screenshot({ path: process.env.SCREEN_DIR + '/' + key + '.png' })
}

for (const width of [320, 360, 390, 430, 768, 1024, 1280, 1366, 1440])
  test('Рабочее место ' + width, async ({ page }) => {
    await page.setViewportSize({ width, height: width === 320 ? 480 : 900 })
    await page.goto('/?planYear=2026&year=2027')
    const first = page.locator('.strong').first()
    await first.waitFor()
    await page
      .locator('.row article,article.row')
      .first()
      .evaluate((row) => {
        row.querySelectorAll('a')[1].textContent = 'Организация' + 'я'.repeat(96)
        row.querySelector('b')!.textContent = '123 456 789 012 345,00 ₽'
      })
    await bounds(page, width + '-catalog')
    if (width < 1024) {
      const menu = page.getByRole('button', { name: 'Меню' })
      await menu.click()
      await expect(page.locator('dialog nav a')).toHaveCount(7)
      await bounds(page, width + '-menu')
      await page.keyboard.press('Escape')
      await expect(menu).toBeFocused()
    }
    if (width < 1280) {
      const filters = page.locator('.toggleFilters')
      await filters.click()
      await page.locator('[name=customerId]').fill('1')
      await bounds(page, width + '-filters')
      await page.keyboard.press('Escape')
      await expect(filters).toBeFocused()
      await filters.click()
      await expect(page.locator('[name=customerId]')).toHaveValue('1')
      await page.keyboard.press('Escape')
      await expect(filters).toBeFocused()
    }
    await first.click()
    await expect(page.locator('.years dd')).toHaveText(['2026', '2027'])
    await bounds(page, width + '-position')
    if ([320, 390, 1366].includes(width)) {
      for (const path of [
        'customers',
        'imports/1?tab=receipts',
        'changes',
        'subscriptions?new=1',
        'notifications',
        'favorites',
      ]) {
        await page.goto('/' + path)
        await page.locator('h1').waitFor()
        await expect(page.locator('[role=status]')).toHaveCount(0)
        await bounds(page, width + '-' + path.split(/[/?]/)[0])
      }
      await page.evaluate(() => (document.documentElement.style.fontSize = '200%'))
      await bounds(page, width + '-text')
    }
  })
