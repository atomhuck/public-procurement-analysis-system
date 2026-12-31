import { test, expect } from '@playwright/test'
import { measure } from './measure'
import { createHash } from 'node:crypto'

// Обе версии читают один неизменяемый стенд. Сравнение по содержимому исключает время получения.
const base = process.env.QA_BASE === '1'
const queries = [
  '',
  'q=тепл',
  'q=георадар',
  'planYear=2026&year=2027',
  'sort=amountDesc&page=400',
  'okpdPrefix=71&minAmount=100&maxAmount=1000000',
  'q=нетрезультата',
]
const journal = ['', 'documents&page=1', 'documents&page=200', 'receipts&page=1', 'receipts&page=400']
test('Измерения L и J', async ({ page, request, baseURL }) => {
  test.setTimeout(600000)
  await page.setViewportSize({ width: 1366, height: 900 })
  expect(baseURL).toBe('http://127.0.0.1:18303')
  const api = '/api/v1/'
  expect((await (await request.get(api + 'catalog')).json()).summary.positions).toBe(100000)
  const run = await (await request.get(api + 'imports/1')).json()
  expect([run.documents.length, run.receipts.length]).toEqual([5000, 10000])
  const paths = [
    ...queries.map((q) => '/?' + q),
    ...(base ? ['/imports/1'] : journal.map((q) => '/imports/1' + (q ? '?tab=' + q : ''))),
  ]
  for (const path of process.env.QA_CATALOG
    ? paths.slice(0, queries.length)
    : process.env.QA_JOURNAL
      ? paths.slice(queries.length)
      : paths) {
    const imports = path.startsWith('/imports')
    const tab = path.includes('tab=')
    const elapsed: number[] = []
    let bytes = 0,
      firstMs = 0
    const httpMs: number[] = []
    let requests = 0
    page.on('request', (req) => {
      if (req.url().includes(api)) requests++
    })
    for (let i = -1; i < 20; i++) {
      const reply = page.waitForResponse((r) =>
        r.url().includes(api + (imports ? 'imports/1' + (base ? '' : '/summary') : 'catalog')),
      )
      const detail = tab
        ? page.waitForResponse((r) =>
            r.url().includes(api + 'imports/1/' + path.split('tab=')[1].split('&')[0]),
          )
        : null
      const start = performance.now()
      await page.goto(path)
      const response = await reply
      expect(response.ok()).toBe(true)
      await response.finished()
      const http = response.request().timing()
      if (i >= 0) httpMs.push(Math.round(http.responseEnd))
      const body = await response.body()
      bytes = body.length
      if (imports && !base) expect(bytes).toBeLessThanOrEqual(32768)
      if (detail) {
        const records = await detail
        expect((await records.json()).items).toHaveLength(25)
        bytes += (await records.body()).length
      }
      if (!imports && i < 0) {
        const { items, years, summary, hasNext } = JSON.parse(body.toString())
        expect(summary.positions === 0).toBe(path.includes('нетрезультата'))
        console.log(
          'CONTROL',
          path,
          createHash('sha256').update(JSON.stringify({ items, years, summary, hasNext })).digest('hex'),
        )
      }
      await page
        .locator(imports ? (tab ? '[data-entry]' : 'article h2') : '.metrics strong')
        .first()
        .waitFor({ timeout: 20000 })
      if (!imports) await page.locator('.strong, .table .panel').first().waitFor()
      await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))))
      const ms = Math.round(performance.now() - start)
      if (i < 0) firstMs = ms
      else elapsed.push(ms)
    }
    page.removeAllListeners('request')
    const stats = measure(elapsed)
    console.log('RESULT', JSON.stringify({ path, firstMs, bytes, requests, httpMs, ...stats }))
    if (!base) expect.soft(stats.p95Ms).toBeLessThanOrEqual(imports ? 1000 : 2000)
  }
})

// Проводится только на копии с проверенной меткой. Возврат к M3 считается отказом кандидата.
test('Полная выдача L', async ({ page, baseURL }) => {
  const method = process.env.QA_METHOD
  test.skip(!method)
  expect(baseURL).toBe('http://127.0.0.1:18303')
  expect(['M2', 'M3', 'M4', 'M5', 'M6']).toContain(method)
  test.setTimeout(900000)
  await page.setViewportSize({ width: 1366, height: 900 })
  await page.route('**/*', route =>
    new URL(route.request().url()).origin === baseURL ? route.continue() : route.abort())
  const profile = process.env.QA_PROFILE ?? 'schemes'
  const prompts: Record<string, [string, string]> = {
    schemes: ['Работы теплоснабжение', 'Обновление схемы теплоснабжения муниципального района и электронной модели'],
    geo: ['Геодезические работы', 'Топографическая съёмка для реконструкции сетей водоснабжения'],
    gis: ['Обновление геопортала', 'Сопровождение муниципальной геоинформационной системы водоканала'],
    eco: ['Экологический мониторинг', 'Оценка воздействия строительства водовода на окружающую среду'],
    design: ['Проектирование водовода', 'Инженерные изыскания для реконструкции сетей водоснабжения'],
  }
  expect(Object.keys(prompts)).toContain(profile)
  await page.goto('/?profile=' + profile)
  const semantic = method === 'M2'
  await page.getByRole('button', { name: semantic ? 'По смыслу' : 'По профилю', exact: true }).click()
  const run = page.getByRole('button', { name: 'Найти', exact: true })
  const times = []
  for (let i = -1; i < 20; i++) {
    const query = prompts[profile][i % 2 ? 0 : 1]
    await page.locator('.semantic input[type=search]').fill(query)
    const reply = page.waitForResponse(r => r.url().endsWith('/api/v1/search'))
    const start = performance.now()
    await run.click()
    const response = await reply
    expect(response.request().postDataJSON()).toMatchObject({ profile, query })
    const data = await response.json()
    if (response.ok()) {
      await expect(page.locator('.hit')).toHaveCount(25)
      await expect(page.getByRole('region', {name:'Сводка по отбору'})).toBeVisible()
      await page.evaluate(() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r))))
    }
    const ms = Math.round(performance.now()-start)
    const good = response.ok() && data.effectiveMode === method && data.summary.positions === 100000 &&
      data.coverage.indexed === 100000 && (data.versions.candidateId ?? '') === (process.env.QA_CANDIDATE ?? '')
    const item = { method, profile, i, ms, httpMs:response.request().timing().responseEnd,
      bytes:(await response.body()).length, actual:data.effectiveMode, status:response.status(),
      version:data.versions?.candidateId, reason:data.fallbackReason, good }
    console.log('ATTEMPT', JSON.stringify(item))
    if (i >= 0) times.push(item)
  }
  const success = times.filter(x => x.good && x.ms <= 2000).length
  console.log('TIMING', JSON.stringify({method, profile, success, ...measure(times.map(x => x.ms))}))
  expect(success).toBeGreaterThanOrEqual(19)
})
