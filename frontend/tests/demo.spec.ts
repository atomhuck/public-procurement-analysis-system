import { test, expect } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'

// У каждого размера свой чистый том. Драйвер дополнительно проверяет demo_guard.
for (const [width, port] of [[390, 18081], [1366, 18084]]) {
  test('Автономная демонстрация ' + width, async ({ page }) => {
    test.setTimeout(300_000)
    const origin = 'http://127.0.0.1:' + port
    const compose = (...args: string[]) =>
      execFileSync('docker', [
        'compose', '--env-file', 'data/pilot.env', '-p', 'procurement-qa' + width,
        '-f', 'compose.yaml', '-f', 'compose.pilot.yaml', '--profile', 'demo', ...args,
      ], {
        cwd: fileURLToPath(new URL('../..', import.meta.url)), encoding: 'utf8', timeout: 60000,
        env: { ...process.env, PILOT_DB: 'procurement_demo', PILOT_PORT: String(port) },
      })
    const submit = (phase: string) => compose('run', '--rm', '--no-deps', 'demo', phase)
    const external: string[] = []
    await page.context().route('**/*', route => {
      if (new URL(route.request().url()).origin === origin) return route.continue()
      external.push(route.request().url())
      return route.abort()
    })
    await page.setViewportSize({ width, height: 900 })
    const start = performance.now()
    expect(submit('baseline')).toContain('applied 100 closed')
    for (const [filter, name, count] of [
      ['customerId=1', 'Заказчик', 100], ['profile=schemes', 'Схемы', 0],
    ] as const) {
      await page.goto(origin + '/?' + filter)
      await page.locator('.metrics').waitFor()
      await page.getByText('Создать подписку').press('Enter')
      await page.getByLabel('Название подписки').fill(name)
      await page.locator('select[name=profile] option[value=schemes]').waitFor({ state: 'attached' })
      await page.getByText('Предпросмотр').press('Enter')
      await expect(page.getByText('Совпадений · ' + count, { exact: true })).toBeVisible()
      await page.getByText('Сохранить').press('Enter')
      await expect(page.getByRole('heading', { name, exact: true })).toBeVisible()
    }
    await page.goto(origin + '/notifications')
    await expect(page.getByText('Сообщений пока нет.')).toBeVisible()
    expect(submit('revision')).toContain('applied 102 closed')
    await page.reload()
    await expect(page.locator('article')).toHaveCount(2)
    await page.getByRole('link', { name: /Разработка схемы/ }).press('Enter')
    await expect(page.getByText(/Версия 1/)).toHaveCount(2)
    await expect(page.getByText('MAX · Отправка выключена')).toBeVisible()
    await page.getByText('Отметить прочитанным', { exact: true }).press('Enter')
    await expect(page.getByText('Отметить непрочитанным')).toBeVisible()
    await page.getByText('Открыть позицию').press('Enter')
    await page.getByText('В избранное', { exact: true }).press('Enter')
    await expect(page.getByText('Убрать из избранного')).toBeVisible()
    await page.goto(origin + '/changes?type=CHANGED')
    await page.locator('article a').press('Enter')
    await expect(page.locator('.pair section').first()).toContainText('100,00 ₽')
    await expect(page.locator('.pair section').last()).toContainText('200,00 ₽')
    expect(submit('revision')).toContain('duplicate 102 closed')
    compose('restart', 'app')
    await expect.poll(async () => {
      try { return (await page.request.get(origin + '/api/v1/notifications')).ok() }
      catch { return false }
    }, { timeout: 60000 }).toBe(true)
    await page.goto(origin + '/notifications')
    await expect(page.locator('article')).toHaveCount(2)
    await expect(page.getByText('Непрочитанные · 1')).toBeVisible()
    await page.goto(origin + '/favorites')
    await expect(page.getByText('Последняя известная позиция')).toBeVisible()
    await page.goto(origin + '/')
    await page.getByLabel('Предмет закупки').fill('Разработка схемы')
    await page.getByLabel('Предмет закупки').press('Enter')
    await page.getByRole('link', { name: /Разработка схемы/ }).press('Enter')
    await page.getByText('← Вернуться').press('Enter')
    await expect(page.getByLabel('Предмет закупки')).toHaveValue('Разработка схемы')
    await expect(page.locator('.strong')).toHaveCount(1)
    expect(external).toEqual([])
    console.log('DEMO', width, 'ms', Math.round(performance.now() - start))
  })
}
