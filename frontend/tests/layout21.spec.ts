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
      count: targets.length,
      minWidth: Math.min(...targets.map((el) => el.offsetWidth)),
      minHeight: Math.min(...targets.map((el) => el.offsetHeight)),
      bad: targets
        .filter((el) => el.offsetWidth < 44 || el.offsetHeight < 44)
        .map((el) => [el.outerHTML.slice(0, 90), el.offsetWidth, el.offsetHeight])
        .slice(0, 4),
    }
  })
  console.log(
    'TARGETS',
    key,
    result.width,
    result.count,
    result.minWidth,
    result.minHeight,
    result.bad.length,
  )
  expect.soft(result.width, key).toBeLessThanOrEqual(page.viewportSize()!.width)
  expect.soft(result.bad, key).toEqual([])
  if (process.env.SCREEN_DIR)
    await page.screenshot({
      path:
        process.env.SCREEN_DIR +
        '/' +
        (await page.evaluate(() => matchMedia('(prefers-reduced-motion: reduce)').matches)) +
        '/' +
        key +
        '.png',
    })
}

for (const reducedMotion of ['reduce', 'no-preference'] as const) {
  test.describe(reducedMotion, () => {
    test.use({ reducedMotion })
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
        // На низких экранах карточка ниже первого экрана. Сохраняем её целиком для сверки переносов.
        if (process.env.SCREEN_DIR) {
          const row = page.locator('.row article,article.row').first()
          await expect(row).toContainText('123 456 789 012 345,00 ₽')
          await row.screenshot({
            path: process.env.SCREEN_DIR + '/' + reducedMotion + '-' + width + '-row.png',
          })
        }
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
          // Сужение видимой области имитирует изменение высоты, физическую клавиатуру проверяем отдельно.
          if (width <= 430) {
            const field = page.locator('[name=customerId]')
            const original = page.viewportSize()!
            await page.setViewportSize({ width, height: 320 })
            await expect(field).toBeFocused()
            await field.scrollIntoViewIfNeeded()
            await expect(field).toBeInViewport({ ratio: 1 })
            await page.setViewportSize(original)
          }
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
  })
}
test('Контраст текста, границ и фокуса на базовых поверхностях', async ({ page }) => {
  await page.goto('/')
  const colors = await page.evaluate(() => {
    const css = getComputedStyle(document.documentElement)
    return ['--ink', '--sub', '--blue', '--nav', '--wash', '--paper'].map((name) =>
      css.getPropertyValue(name).trim(),
    )
  })
  // Приводим каналы sRGB к линейной яркости до сравнения поверхностей.
  function luminance(hex: string) {
    if (hex.length === 4) hex = '#' + Array.from(hex.slice(1), (ch) => ch + ch).join('')
    const channels = hex
      .slice(1)
      .match(/../g)!
      .map((x) => parseInt(x, 16) / 255)
      .map((x) => (x <= 0.04045 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4))
    return channels[0] * 0.2126 + channels[1] * 0.7152 + channels[2] * 0.0722
  }
  function ratio(a: string, b: string) {
    const x = luminance(a),
      y = luminance(b)
    return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05)
  }
  const [ink, sub, blue, nav, wash, paper] = colors
  for (const text of [ink, sub, blue])
    for (const bg of [paper, wash]) expect(ratio(text, bg)).toBeGreaterThanOrEqual(4.5)
  expect(ratio('#c4d6e5', nav)).toBeGreaterThanOrEqual(4.5)
  for (const [color, bg] of [
    ['#134f99', paper],
    ['#89edda', nav],
    ['#74859a', paper],
    ['#78879a', paper],
  ])
    expect(ratio(color, bg)).toBeGreaterThanOrEqual(3)
})
