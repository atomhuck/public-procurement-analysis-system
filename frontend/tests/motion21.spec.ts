import { test, expect } from '@playwright/test'
import { measure } from './measure'

for (const reducedMotion of ['reduce', 'no-preference'] as const)
  test('Панель, прерывание и фокус ' + reducedMotion, async ({ page }) => {
    await page.emulateMedia({ reducedMotion })
    await page.setViewportSize({ width: 390, height: 700 })
    await page.goto('/')
    const toggle = page.locator('.toggleFilters')
    await page.locator('.strong').first().waitFor()
    for (let n = 0; n < 5; n++) {
      await toggle.focus()
      await page.keyboard.press('Enter')
      await expect(page.locator('dialog[open]')).toHaveCount(1)
      await page.keyboard.press('Shift+Tab')
      await expect(page.locator('dialog :focus')).toHaveCount(1)
      await page.keyboard.press('Escape')
      await page.keyboard.press('Escape')
      await expect(toggle).toBeFocused()
    }
    await toggle.click()
    await page.emulateMedia({ reducedMotion: 'reduce' })
    expect(await page.evaluate(() => document.getAnimations().length)).toBe(0)
    await page.setViewportSize({ width: 1366, height: 800 })
    await expect(page.locator('dialog[open]')).toHaveCount(0)
    await expect(page.locator('#filters')).toHaveCount(1)
    await expect(page.locator('#filters select')).toBeFocused()
  })

for (const width of [390, 1366])
  for (const reducedMotion of ['reduce', 'no-preference'] as const)
    test('Кадры ' + width + ' ' + reducedMotion, async ({ page }) => {
      test.skip(!process.env.QA_FRAMES)
      test.setTimeout(180000)
      await page.emulateMedia({ reducedMotion })
      await page.setViewportSize({ width, height: 820 })
      await page.goto('/')
      await page.locator('.strong').first().waitFor()
      let reads = 0
      page.on('request', (r) => {
        if (r.url().includes('/api/v1/')) reads++
      })
      for (const kind of ['filter', 'card']) {
        const first: number[] = [],
          ready: number[] = [],
          last: number[] = []
        for (let i = 0; i < 20; i++) {
          const trigger = kind === 'filter' ? '#lookup button' : '.strong'
          if (kind === 'filter') await page.locator('#lookup input').fill(i % 2 ? 'тепл' : 'георадар')
          await page.locator(trigger).first().waitFor()
          const sample = await page.evaluate(
            ({ trigger, kind }) =>
              new Promise<number[]>((resolve) => {
                const button = document.querySelector<HTMLElement>(trigger)!
                const old = document.querySelector('.strong')
                const start = performance.now()
                button.click()
                let ack = 0,
                  data = 0
                function frame() {
                  const elapsed = Math.ceil(performance.now() - start)
                  if (!ack && (!old?.isConnected || document.querySelector('[role=status]'))) ack = elapsed
                  if (ack && !data && document.querySelector(kind === 'card' ? '.funds' : '.strong'))
                    data = elapsed
                  if (data && !document.getAnimations().length) resolve([ack, data, elapsed])
                  else requestAnimationFrame(frame)
                }
                requestAnimationFrame(frame)
              }),
            { trigger, kind },
          )
          first.push(sample[0])
          ready.push(sample[1])
          last.push(sample[2])
          if (kind === 'card') await page.locator('.back').click()
        }
        console.log(
          'FRAMES',
          width,
          reducedMotion,
          kind,
          reads,
          JSON.stringify([first, ready, last].map(measure)),
        )
        expect.soft(measure(first).maxMs).toBeLessThanOrEqual(100)
      }
    })
