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
  expect(baseURL).toBe('http://127.0.0.1:18121')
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
