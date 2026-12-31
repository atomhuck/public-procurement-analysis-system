import { test, expect, type BrowserContext, type Page } from '@playwright/test'
import { randomUUID } from 'node:crypto'

const widths = [320, 360, 390, 430, 768, 1024, 1280, 1366, 1440]
test.beforeEach(async ({ context, baseURL }) => {
  expect(baseURL).toBe('http://127.0.0.1:18300')
  await context.route('**/*', route =>
    new URL(route.request().url()).origin === baseURL ? route.continue() : route.abort())
})

async function bounds(page: Page, width: number) {
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
  expect(await page.locator('.models').evaluate(node =>
    [...node.querySelectorAll('button,select,input,a,summary')].filter(el => {
      const rect = el.getBoundingClientRect()
      return rect.width && (rect.width < 44 || rect.height < 44)
    }).map(el => el.tagName))).toEqual([])
}

test('стенд · гость видит пять направлений без команд владельца', async ({page}) => {
  await page.goto('/models')
  await expect(page.getByRole('heading', { name: 'Модели', exact: true })).toBeVisible()
  await expect(page.locator('[data-model-profile]')).toHaveCount(5)
  for (const id of ['design', 'schemes', 'geo', 'gis', 'eco']) {
    await page.getByRole('combobox', { name:'Профиль', exact:true }).selectOption(id)
    await expect(page.getByRole('region', {name:'В поиске'})).toContainText(/M[3456]/)
    await expect(page.getByRole('button', { name: /обучение|Подтвердить|Включить|Отключить|Вернуть предыдущую/ })).toHaveCount(0)
  }
  for (const width of widths) {
    await page.setViewportSize({width,height:800})
    await bounds(page, width)
  }
})

// Изменяющие запросы владельца замкнуты на локальный сценарий. Никаких прав и записей в БД стенда.
async function ownerFixture(context: BrowserContext) {
  const cutoff = '2026-10-04T08:00:00Z'
  const datasetId = randomUUID()
  const runId = randomUUID()
  const version = randomUUID()
  const reportId = randomUUID()
  const rejected = randomUUID()
  const history: object[] = []
  const pending = new Map<string, { action: string; permission: string }>()
  let owner = false, revision = 0, stage = ''
  let candidateId: string | null = null
  const expiresAt = () => new Date(Date.now()+120000).toISOString()
  await context.route('**/api/v1/models/**', async route => {
    const req = route.request()
    const path = new URL(req.url()).pathname.split('/models/')[1]
    const json = (value: unknown, status = 200) => route.fulfill({ json:value, status })
    const method = candidateId ? 'M6' : 'M3'
    const profile = { profile:'schemes', revision, method, candidateId, positive:40, negative:30, priority:2, deferred:4 }
    if (path === 'owner-session') {
      owner = req.method() === 'POST'
      return json({expiresAt:expiresAt()})
    }
    const session = { owner, configured:true, expiresAt:owner ? expiresAt() : null }
    if (path === 'profiles') return json({ ...session, profiles:[profile] })
    if (!owner) return json({},403)
    if (path === 'profiles/schemes') return json({ ...session, profiles:[profile],
      datasets:[{datasetId, origin:'expert', cutoff, groups:6, newDecisions:3}],
      runs:stage ? [{runId, stage, method:'M6', datasetId, createdAt:cutoff, updatedAt:cutoff,
        reason:stage === 'insufficient' ? 'few_labels' : null, progress:{}}] : [],
      versions:[
        {candidateId:version, method:'M6', origin:'expert', cutoff, reportId, result:'ready',
          state:candidateId ? 'active' : revision ? 'retired' : 'ready', previous:revision > 0 && !candidateId},
        {candidateId:rejected, method:'M5', origin:'expert', cutoff, result:'quality', state:'rejected'},
      ] })
    if (path === 'profiles/schemes/history') return json(history)
    if (path.startsWith('candidates/')) return json({
      metrics:{ndcg:path.endsWith(rejected) ? .45 : .8, recall:.91},
      active:{ndcg:.62, recall:.9}, formula:{ndcg:.61, recall:.9},
      positive:40, negative:35, customers:4, parity:true,
      performance:{ positions:100000, attempts:20, withinTwoSeconds:19 },
    })
    expect(req.method()).toBe('POST')
    expect(req.headers()['x-csrf-token']).toBeTruthy()
    expect(req.headers()['idempotency-key']).toMatch(/^[a-f0-9-]{36}$/)
    if (req.headers()['if-match'] !== String(revision)) return json({},409)
    const body = req.postDataJSON()
    if (path.endsWith('/runs')) {
      expect(body).toEqual({ datasetId, method:'M6' })
      stage = 'training'
      return json({runId, stage},202)
    }
    if (path.endsWith('/intents')) {
      const intentId = randomUUID(), permission = randomUUID()
      const disable = body.action === 'disable'
      expect(body.candidateId).toBe(disable ? null : version)
      expect(body.reportId).toBe(disable ? null : reportId)
      pending.set(intentId, { action:body.action, permission })
      return json({ ...profile, ...body, intentId, permission, method:disable ? 'M3' : 'M6',
        previousId:candidateId, expiresAt:expiresAt(), state:'issued' })
    }
    const intent = pending.get(body.intentId)!
    pending.delete(body.intentId)
    if (path.endsWith('/cancel')) return json({state:'cancelled'})
    expect(path).toBe('profiles/schemes/confirm')
    expect(body.permission).toBe(intent.permission)
    const previousId = candidateId
    candidateId = intent.action === 'disable' ? null : version
    revision++
    history.unshift({ revision, previousId, candidateId, action:intent.action, result:'applied', actor:'owner', recordedAt:cutoff })
    return json({ state:'consumed', revision, candidateId, method:candidateId ? 'M6' : 'M3' })
  })
  return { history, pending, version, finish:() => { stage = 'insufficient' } }
}

const action = (page:Page, name:string) => page.getByRole('button',{name, exact:true})
async function login(page: Page) {
  await page.goto('/models')
  await page.getByLabel('Секрет владельца').fill(randomUUID())
  await action(page,'Войти').press('Enter')
  await expect(page.getByText('Проверена, ждёт подтверждения')).toBeVisible()
}

for (const reducedMotion of ['reduce','no-preference'] as const) {
  for (const width of widths) {
    test('ответы API · решение владельца ' + width + ' ' + reducedMotion, async ({context,page}) => {
      const state = await ownerFixture(context)
      await page.emulateMedia({reducedMotion})
      await page.setViewportSize({width, height:width === 320 ? 480 : 800})
      await login(page)
      await expect(page.getByText(/Не пройдены пороги качества/)).toBeVisible()
      await expect(action(page,'Включить M5')).toHaveCount(0)
      await bounds(page,width)
      const activate = action(page,'Включить M6')
      await activate.press('Enter')
      const dialog = page.getByRole('dialog')
      await expect(dialog.getByRole('button',{name:'Отмена'})).toBeFocused()
      await expect(dialog).toContainText('Подписки не изменятся')
      await bounds(page,width)
      await page.keyboard.press('Escape')
      await expect(activate).toBeFocused()
      expect(state.pending.size).toBe(0)
      await activate.press('Enter')
      expect(state.history).toHaveLength(0)
      await action(page,'Подтвердить включение M6').press('Enter')
      const active = page.getByRole('region',{name:'В поиске'})
      await expect(active).toContainText(state.version)
      await expect(page.getByRole('region',{name:'История профиля'})).toContainText('Включение')
      await action(page,'Отключить и вернуть M3').click()
      await action(page,'Подтвердить отключение').click()
      await expect(active).toContainText('M3')
      await action(page,'Вернуть предыдущую версию M6').click()
      await action(page,'Подтвердить возврат M6').click()
      await expect(active).toContainText(state.version)
      expect(state.history).toHaveLength(3)
      await bounds(page,width)
    })
  }
}

test('ответы API · восстановление после перезагрузки, нехватка данных и конфликт двух вкладок', async ({context,page}) => {
  const state = await ownerFixture(context)
  await login(page)
  await page.getByLabel('Метод обучения').selectOption('M6')
  await action(page,'Запустить обучение').click()
  await expect(page.getByText('Идёт обучение')).toBeVisible()
  await page.reload()
  await expect(page.getByText('Идёт обучение')).toBeVisible()
  await expect(action(page,'Запустить обучение')).toBeDisabled()
  state.finish()
  await expect(page.getByText('Недостаточно данных')).toBeVisible({timeout:8000})
  await action(page,'Включить M6').click()
  const second = await context.newPage()
  await second.goto('/models')
  await action(second,'Включить M6').click()
  await action(second,'Подтвердить включение M6').click()
  await expect(second.getByRole('region',{name:'В поиске'})).toContainText(state.version)
  await action(page,'Подтвердить включение M6').click()
  await expect(page.getByRole('alert')).toContainText('Обновите решение')
  await expect(page.getByRole('region',{name:'В поиске'})).toContainText(state.version)
  expect(state.history).toHaveLength(1)
})
