import { expect, test, type Locator, type Page } from '@playwright/test'
import { mkdir, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'

const origin = 'http://127.0.0.1:18300'
const comparePath = '/api/v1/search/compare'
const evidence = fileURLToPath(new URL('../../data/qa30/ux/access30/', import.meta.url))
const widths = [320, 360, 390, 430, 768, 1024, 1280, 1366, 1440]
const methods = ['M1', 'M2', 'M3', 'M4', 'M5', 'M6']
const sections = [
  ['/', 'Каталог'],
  ['/customers', 'Заказчики'],
  ['/changes', 'Изменения'],
  ['/favorites', 'Избранное'],
  ['/subscriptions', 'Подписки'],
  ['/notifications', 'Входящие'],
  ['/imports', 'Загрузки'],
  ['/quarantine', 'Карантин'],
  ['/models', 'Модели'],
] as const

test.use({ baseURL: origin, serviceWorkers: 'block' })

const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true })

/** Измеряем цель вместе с подписью флажка. Прокрутка внутри таблицы допустима. */
async function measure(page: Page) {
  return page.evaluate(async () => {
    const animations = document.getAnimations()
    await Promise.allSettled(animations.filter(a => a.effect?.getTiming().iterations !== Infinity)
      .map(a => a.finished))
    const root = document.querySelector('dialog[open]') ?? document
    const targets = Array.from(root.querySelectorAll<HTMLElement>(
      'a[href],button,input:not([type=checkbox]),select,summary,label.check',
    )).filter(el => el.offsetWidth && el.offsetHeight && getComputedStyle(el).visibility === 'visible')
    return {
      width: document.documentElement.scrollWidth,
      reduced: matchMedia('(prefers-reduced-motion: reduce)').matches,
      animations: animations.length,
      targets: targets.length,
      minWidth: Math.min(...targets.map(el => el.offsetWidth)),
      minHeight: Math.min(...targets.map(el => el.offsetHeight)),
      small: targets.filter(el => el.offsetWidth < 44 || el.offsetHeight < 44)
        .map(el => [el.localName, el.className, el.offsetWidth, el.offsetHeight]),
    }
  })
}

/** Потеря фокуса проверяется отдельно, поскольку Chromium без окна может считать обе вкладки видимыми. */
async function switchTab(page: Page, input: Locator) {
  await input.focus()
  await expect(input).toBeFocused()
  await input.blur()
  await expect(input).not.toBeFocused()
  const other = await page.context().newPage()
  try {
    await other.goto('/models')
    await other.bringToFront()
    await expect(other.getByRole('region', { name: 'В поиске' })).toBeVisible()
    return await page.evaluate(() => document.visibilityState)
  } finally {
    await page.bringToFront()
    await other.close()
    await expect.poll(() => page.evaluate(() => document.visibilityState)).toBe('visible')
  }
}

for (const reducedMotion of ['reduce', 'no-preference'] as const) {
  test.describe(reducedMotion, () => {
    test.use({ reducedMotion })

    for (const width of widths) {
      test('Девять разделов, сравнение и справка · ' + width, async ({ page, context, baseURL }, info) => {
        expect(baseURL).toBe(origin)
        const directory = join(evidence, reducedMotion, String(width))
        await mkdir(directory, { recursive: true })
        const screens: Record<string, Awaited<ReturnType<typeof measure>>> = {}
        const blocked: string[] = []
        const visited: string[] = []
        let compared: string[] = []
        let comparisons = 0
        let background = ''
        let complete = false

        // В API только чтение. POST сравнения не сохраняет правила, оценки или выбор модели.
        await context.route('**/*', route => {
          const req = route.request()
          const url = new URL(req.url())
          const compare = req.method() === 'POST' && url.pathname === comparePath
          if (url.origin !== origin || (req.method() !== 'GET' && !compare)) {
            blocked.push(url.origin === origin ? req.method() + ' ' + url.pathname : 'Внешняя сеть')
            return route.abort()
          }
          if (compare) comparisons++
          return route.continue()
        })
        await context.routeWebSocket('**/*', socket => {
          blocked.push('WebSocket')
          return socket.close()
        })
        await page.setViewportSize({ width, height: width === 320 ? 480 : 900 })
        const nav = page.getByRole('navigation', { name: 'Разделы' })
        const menu = button(page, 'Меню')
        const compact = width < 1024
        const dialog = page.getByRole('dialog', { name: 'Меню' })

        async function capture(name: string, area?: Locator) {
          const size = screens[name] = await measure(page)
          const label = width + ' · ' + name
          expect.soft(size.reduced, label).toBe(reducedMotion === 'reduce')
          if (size.reduced) expect.soft(size.animations, label).toBe(0)
          expect.soft(size.targets, label).toBeGreaterThan(0)
          expect.soft(size.width, label).toBeLessThanOrEqual(width)
          expect.soft(size.small, label).toEqual([])
          const path = join(directory, name + '.png')
          if (area) await area.screenshot({ path })
          else await page.screenshot({ path })
        }

        try {
          await page.goto('/?profile=schemes')
          await expect(page.getByRole('heading', { name: 'Каталог позиций' })).toBeVisible()
          await page.keyboard.press('Tab')
          const skip = page.getByRole('link', { name: 'К содержанию' })
          await expect(skip).toBeFocused()
          await expect(skip).toBeInViewport()
          await expect(skip).toHaveCSS('outline-style', 'solid')
          if (compact) {
            await menu.press('Enter')
            await expect(button(page, 'Закрыть')).toBeFocused()
          }
          await expect(nav.getByRole('link')).toHaveCount(sections.length)
          for (const [path, title] of sections)
            await expect(nav.locator('a[href="' + path + '"]')).toContainText(title)
          await expect(nav.locator('[aria-current=page]')).toHaveAttribute('href', '/')
          if (compact) {
            await capture('menu')
            await page.keyboard.press('Shift+Tab')
            await expect(nav.getByRole('link').last()).toBeFocused()
            await page.keyboard.press('Tab')
            await expect(button(page, 'Закрыть')).toBeFocused()
            await page.keyboard.press('Escape')
            await expect(menu).toBeFocused()
          }

          for (const [path, title] of sections) {
            await test.step(title, async () => {
              if (path !== '/') {
                if (compact) await menu.press('Enter')
                await nav.locator('a[href="' + path + '"]').press('Enter')
                if (compact) await expect(dialog).toHaveCount(0)
                await expect(page).toHaveURL(origin + path)
              }
              await expect(page.locator('main h1')).toHaveText(path === '/' ? 'Каталог позиций' : title)
              await expect(page.getByText('Получаем данные…', { exact: true })).toHaveCount(0)
              await expect(page.locator('.panel[role=alert]')).toHaveCount(0)
              if (path === '/models') {
                await expect(page.locator('[data-model-profile]')).toHaveCount(5)
                await expect(page.getByRole('region', { name: 'В поиске' })).toContainText(/M[3456]/)
                await expect(page.getByRole('region', { name: 'Состояние индекса' })).toBeVisible()
              }
              await capture(path.slice(1) || 'catalog')
              visited.push(title)
            })
          }

          await test.step('Сравнение по одному запросу', async () => {
            await page.getByRole('link', { name: 'К каталогу →' }).press('Enter')
            await expect(page).toHaveURL(origin + '/?profile=schemes')
            await button(page, 'По профилю').press('Enter')
            await button(page, 'Пример запроса').press('Enter')
            const input = page.getByRole('searchbox', { name: 'Запрос по профилю' })
            await expect(input).not.toHaveValue('')
            const draft = await input.inputValue()
            const response = page.waitForResponse(r => r.url() === origin + comparePath)
            await button(page, 'Сравнить режимы').press('Enter')
            const result = await response
            expect(result.status()).toBe(200)
            const data = await result.json()
            compared = Object.keys(data.methods)
            expect(compared).toContain('M1')
            const comparison = page.getByRole('region', { name: 'Сравнение мест' })
            const table = comparison.getByRole('table')
            await expect(table.getByRole('columnheader')).toHaveText(['Закупка', ...compared])
            await expect(table.getByRole('rowheader').first()).toBeVisible()
            for (const method of data.unavailable)
              await expect(comparison).toContainText(method + ' недоступен')
            const order = await table.innerText()
            await capture('comparison', comparison)

            const toggle = button(page, 'Методы ВКР')
            await toggle.press('Enter')
            await expect(toggle).toHaveAttribute('aria-expanded', 'true')
            const help = page.getByRole('region', { name: 'Методы ВКР' })
            await expect(help.locator('dt')).toHaveText(methods.map(m => new RegExp('^' + m + ' · ')))
            await expect(help.locator('dd')).toHaveText(methods.map(() => /\S/))
            await expect(help.locator('button,input,select')).toHaveCount(0)
            await capture('methods', help)

            background = await switchTab(page, input)
            await expect(input).toHaveValue(draft)
            await expect(button(page, 'По профилю')).toHaveAttribute('aria-pressed', 'true')
            await expect(help).toBeVisible()
            await toggle.press('Enter')
            await expect(help).toHaveCount(0)
            await expect(toggle).toBeFocused()
            expect(await table.innerText()).toBe(order)
            await button(page, 'Закрыть сравнение').press('Enter')
            await expect(comparison).toHaveCount(0)
            await expect(input).toHaveValue(draft)
            expect(comparisons).toBe(1)
          })
          expect(blocked).toEqual([])
          complete = true
        } finally {
          const ok = complete && info.errors.length === 0
          const report = { ok, width, reducedMotion, visited, compared, comparisons, background, blocked, screens }
          await writeFile(join(directory, 'report.json'), JSON.stringify(report, null, 2) + '\n')
          console.log('T094', width, reducedMotion, ok ? 'пройдено' : 'ошибка',
            '· разделы', visited.length + '/9', '· сравнение', compared.join(',') || 'нет',
            '· вкладка', background || 'нет', '· блокировок', blocked.length, '·', directory)
        }
      })
    }
  })
}

// Геометрия окна 1280×960 при двукратном масштабе. Реальный браузер и диктора проверяет участник.
test('Клавиатура и компоновка при эквиваленте 200%', async ({ browser }) => {
  const context = await browser.newContext({ baseURL:origin,viewport:{width:640,height:480},
    deviceScaleFactor:2,reducedMotion:'reduce',serviceWorkers:'block' })
  try {
    await context.route('**/*', route =>
      new URL(route.request().url()).origin === origin && route.request().method() === 'GET'
        ? route.continue() : route.abort())
    const page = await context.newPage()
    for (const [path,title] of sections) {
      await page.goto(path)
      await expect(page.getByRole('heading', {level:1}).first()).toBeVisible()
      await page.keyboard.press('Tab')
      const skip = page.getByRole('link',{name:'К содержанию'})
      await expect(skip).toBeFocused()
      await skip.press('Enter')
      await expect(page.locator('main')).toBeInViewport()
      const dimensions = await measure(page)
      expect(dimensions.width,title).toBeLessThanOrEqual(640)
      expect(dimensions.small,title).toEqual([])
      await page.screenshot({path:join(evidence,'zoom',title+'.png')})
    }
  } finally { await context.close() }
})
