import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter, Routes, Route, useNavigate } from 'react-router-dom'
import Catalog from '../../pages/Catalog'
import { PositionDecision } from './SemanticSearch'
import { useLocation } from 'react-router-dom'

const example = 'Разработка и актуализация схем теплоснабжения муниципальных образований'
const title = 'Корректировка существующей схемы теплоснабжения'
const position = {
  id: '18', title, customerId: '4', customerName: 'Учебный заказчик', planYear: 2026,
  planNumber: '000000000000000001', plannedYear: 2027, amount: '1001.05', version: 1, currentVersion: 1,
  number: '0001', ikz: '1'.padStart(36, '0'), published: '2026-01-03', fetched: '2026-12-01T10:00:00Z',
  codes: { '71.12.1': 'Исходный код' }, payments: { 2027: '1001.05' }, cardUrl: 'about:blank#demo',
}
const status = {
  state: 'partial', eligible: 100, indexed: 80, pending: 19, failed: 1,
  years: [{ planYear: 2026, state: 'building' }], copyUpdatedAt: null, version: 'v1',
}
const summary = { positions: 80, customers: 1, total: '1001.05', missing: 1 }
const result = {
  requestedMode: 'semantic', configuredMethod: 'M2', effectiveMode: 'M2', fallbackReason: null,
  versions: { encoder: 'e5-local' }, capabilities: { feedback: false }, page: 1, pageSize: 25,
  hasNext: true, snapshot: 's1', summary, warnings: ['Идёт индексация'],
  coverage: { ...status, index: status },
  items: [{
    key: '44:61:1:1:1', rank: 1, score: 84, position,
    factors: [{ code: 'S', applicable: true, explanation: 'Смысловая близость по модели E5',
                contribution: 84, fragments: [], version: 'e5' }],
    feedback: null, contextToken: null,
  }],
}

const post = vi.fn<(options: RequestInit) => Promise<Response>>()
const health = vi.fn<() => Promise<Response>>()
const catalog = vi.fn()
const reviews = vi.fn()
const feedback = { value: 'clear', priority: false, revision: 0 }
const rated = { value: 'suitable', priority: true, revision: 1 }
const entry = { ...result.items[0], contextToken: 'nonce', feedback }
beforeEach(() => {
  vi.stubGlobal('scrollTo', vi.fn())
  vi.stubGlobal('matchMedia', () => ({ matches: false, addEventListener() {}, removeEventListener() {} }))
  health.mockResolvedValueOnce(Response.json(status)).mockImplementation(async () => Response.json(status))
  post.mockImplementation(async () => Response.json(result))
  vi.stubGlobal('fetch', vi.fn(async (url: string, options: RequestInit) => {
    if (url === '/api/v1/csrf') return Response.json({ token: 'local' })
    if (url === '/api/v1/profiles') return Response.json([{ id: 'schemes', name: 'Схемы и программы' }])
    if (url === '/api/v1/search/status') return health()
    if (url === '/api/v1/search/reviews') return reviews(options)
    if (url === '/api/v1/search/feedback/18') return Response.json(rated)
    if (url === '/api/v1/search/compare') return post(options)
    if (url === '/api/v1/search') return post(options)
    if (url.startsWith('/api/v1/catalog')) {
      catalog(url)
      return Response.json({ items: [], summary, years: [], coverage: { plans: 10 }, page: 1 })
    }
    throw new Error('Вне каталога')
  }))
})
afterEach(() => {
  cleanup()
  sessionStorage.clear()
  vi.unstubAllGlobals()
  vi.resetAllMocks()
})

function Back() {
  const navigate = useNavigate()
  const url = useLocation()
  return <><PositionDecision id="18" source={url.state.searchKey} />
    <button onClick={() => navigate(-1)}>Вернуться в поиск</button></>
}
function show(params = '') {
  return render(
    <MemoryRouter initialEntries={[{ pathname: '/', search: params, key: crypto.randomUUID() }]}>
      <Routes>
        <Route path="/" element={<Catalog />} />
        <Route path="/positions/:id" element={<Back />} />
      </Routes>
    </MemoryRouter>,
  )
}
const button = (name: string) => screen.getByRole('button', { name })
const click = (name: string) => fireEvent.click(button(name))
const input = () => screen.getByRole('searchbox', { name: 'Запрос по смыслу' }) as HTMLInputElement
const setText = (value: string) => fireEvent.change(input(), { target: { value } })
const search = (value = 'теплосети') => { setText(value); click('Найти') }
const body = (n = 0) => JSON.parse(post.mock.calls[n][0].body as string)

test('B0 без вызова модели, явное действие, общие фильтры, охват и возврат', async () => {
  show('?q=тепл&planYear=2026&year=2027&profile=schemes&sort=amountAsc')
  expect(button('По правилам').getAttribute('aria-pressed')).toBe('true')
  expect(health).not.toHaveBeenCalled()
  click('По смыслу')
  await screen.findByText(/80 из 100/)
  expect(screen.getByText(/2026.*сбор|сбор.*2026/i)).toBeTruthy()
  expect(screen.getByText(/обновлени.*неизвестно/i)).toBeTruthy()
  search('   ')
  expect(screen.getByRole('alert').textContent).toContain('Введите')
  click('Пример запроса')
  expect(input().value).toBe(example)
  expect(post).not.toHaveBeenCalled()
  click('Найти')
  await screen.findByText('Почему в выдаче')
  expect(body()).toEqual({ mode: 'semantic', query: example, profile: 'schemes',
    filters: { year: '2027', planYear: '2026' }, page: 1 })
  expect(post.mock.calls[0][0].headers).toMatchObject({ 'X-CSRF-Token': 'local' })
  expect(screen.getByText('Смысловая близость по модели E5')).toBeTruthy()
  expect(screen.getByText('Идёт индексация')).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Подходит' })).toBeNull()
  click('По правилам')
  expect((screen.getByLabelText('Предмет закупки') as HTMLInputElement).value).toBe('тепл')
  expect(screen.getByRole('link', { name: 'Создать подписку' }).getAttribute('href')).not.toContain('query=')
  click('По смыслу')
  expect(input().value).toBe(example)
  click('Очистить')
  expect(input().value).toBe('')
})

test('503 с явным выходом, 409 открывает первую страницу, старый запрос не меняется вместе с вводом', async () => {
  post.mockResolvedValueOnce(Response.json({ message: 'E5 недоступна' }, { status: 503 }))
  show()
  click('По смыслу')
  search()
  expect((await screen.findByRole('alert')).textContent).toContain('E5 недоступна')
  setText('правка ещё не отправлена')
  click('Повторить поиск')
  await screen.findByText('Почему в выдаче')
  post.mockResolvedValueOnce(Response.json({ message: 'Снимок изменился' }, { status: 409 }))
  click('Далее')
  await screen.findByRole('alert')
  expect(body(2)).toMatchObject({ query: 'теплосети', page: 2, snapshot: 's1' })
  click('Обновить с первой страницы')
  await waitFor(() => expect(post).toHaveBeenCalledTimes(4))
  expect(body(3)).toEqual(body())
  expect(input().value).toBe('правка ещё не отправлена')
})

test('отмена прерывает чтение POST, запоздалый ответ не возвращает список', async () => {
  let finish!: (response: Response) => void
  post.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  show()
  click('По смыслу')
  search()
  await waitFor(() => expect(post).toHaveBeenCalledTimes(1))
  click('Отменить')
  expect(post.mock.calls[0][0].signal?.aborted).toBe(true)
  finish(Response.json(result))
  await screen.findByText(/80 из 100/)
  expect(screen.queryByText('Почему в выдаче')).toBeNull()
})

test('пустой отбор отличается от ожидания индекса, условия и страница видны после возврата', async () => {
  const empty = { ...result, items: [], hasNext: false, summary: { ...summary, positions: 0, missing: 0 } }
  post.mockResolvedValueOnce(Response.json({ ...empty, coverage: { ...status, indexed: 0 } }))
    .mockResolvedValueOnce(Response.json({ ...empty, coverage: { ...status, eligible: 0, indexed: 0 } }))
  show()
  click('По смыслу')
  fireEvent.change(screen.getByLabelText('Год плана'), { target: { value: '2026' } })
  await screen.findByText('Схемы и программы')
  fireEvent.change(screen.getByLabelText('Направление'), { target: { value: 'schemes' } })
  search()
  await screen.findByText('Ожидаем индексацию позиций.')
  expect(body().filters).toEqual({ planYear: '2026' })
  click('Найти')
  await screen.findByText('По этим условиям позиций нет.')
  click('Найти')
  await screen.findByText('Почему в выдаче')
  post.mockResolvedValueOnce(Response.json({ ...result, page: 2, hasNext: false, items: [{
    ...result.items[0], position: { ...position, plannedYear: null, codes: '71' },
  }] }))
  click('Далее')
  await screen.findByText('ОКПД2 · 71')
  click(title)
  fireEvent.click(screen.getByText('Открыть позицию'))
  click('Вернуться в поиск')
  await screen.findByText('Почему в выдаче')
  expect(input().value).toBe('теплосети')
  click('Назад')
  await screen.findByText('Далее')
  expect(body(4).page).toBe(1)
  click('По правилам')
  expect((screen.getByLabelText('Год плана') as HTMLInputElement).value).toBe('2026')
})

test('можно повторить проверку охвата после сбоя', async () => {
  health.mockReset().mockRejectedValueOnce(new Error('Связь потеряна')).mockResolvedValueOnce(Response.json({
    ...status, years: [{ planYear: 2026, state: 'ready' }], copyUpdatedAt: position.fetched,
  }))
  show()
  click('По смыслу')
  await screen.findByText('Проверить ещё раз')
  click('Проверить ещё раз')
  await screen.findByText(/сбор завершён/)
})

test('сигнал отмены выдачи не применяется к изменяющему POST', async () => {
  const { api } = await import('../../api/client')
  const call = vi.fn(async (_url: string, _options: RequestInit) => Response.json({ token: 'test' }))
  vi.stubGlobal('fetch', call)
  await api('/subscriptions', 'POST', {}, {}, AbortSignal.abort())
  expect(call.mock.calls[1][1].signal).toBeUndefined()
})

test('профиль смягчается, обязательные условия и текст остаются, подписка берёт только B0', async () => {
  const hybrid = { ...result, requestedMode: 'hybrid', effectiveMode: 'M3',
    versions: { ...result.versions, scoring: 'hybrid-1', preferences: 'synthetic-1' } }
  post.mockResolvedValueOnce(Response.json({ ...hybrid, fallbackReason: 'no_active_model' }))
    .mockResolvedValueOnce(Response.json({ ...hybrid, fallbackReason: 'no_profile' }))
  show('?q=тепл&profile=schemes&okpdPrefix=71&exclude=газ')
  click('По смыслу')
  setText('Свободное описание работ')
  click('По профилю')
  const box = screen.getByRole('searchbox', { name: 'Запрос по профилю' }) as HTMLInputElement
  expect(box.value).toBe('Свободное описание работ')
  click('Найти')
  await screen.findByText(/нет активной обученной модели/)
  expect(body()).toEqual({ query: box.value, mode: 'hybrid', profile: 'schemes',
    filters: { okpdPrefix: '71', exclude: 'газ' }, page: 1 })
  fireEvent.change(screen.getByLabelText('Направление'), { target: { value: '' } })
  click('Найти')
  await screen.findByText(/Без направления учитываются/)
  click('По правилам')
  const href = screen.getByRole('link',{ name: 'Создать подписку' }).getAttribute('href')!
  expect(decodeURIComponent(href)).not.toContain('Свободное')
  expect(href).toContain('profile=schemes')
})

test('журнал без E5, страницы, ошибка и обновление без самопроизвольной отправки черновика', async () => {
  const page = { items: [entry, { ...entry, contextToken: 'nonce2', archived: true,
    position: { ...position, id: '19' } }], page: 1, hasNext: true }
  reviews.mockRejectedValueOnce(new Error('Ошибка чтения'))
    .mockResolvedValueOnce(Response.json(page))
    .mockResolvedValueOnce(Response.json({ items: [], page: 2, hasNext: false }))
    .mockResolvedValueOnce(Response.json(page))
    .mockResolvedValueOnce(Response.json({ ...page, items: [{ ...entry, archived: true }] }))
  show('?year=2027')
  click('По смыслу')
  setText('Сети')
  click('Мои оценки')
  await screen.findByText('Ошибка чтения')
  click('Обновить список')
  await screen.findByText('Следующие решения')
  click('Приоритетная')
  await screen.findByText('Решение сохранено')
  click('Следующие решения')
  await screen.findByText('Позиции с таким статусом не найдены.')
  click('Предыдущие решения')
  await screen.findByText('Следующие решения')
  fireEvent.change(screen.getByLabelText('Статус решения'), { target: { value: 'rated' } })
  await waitFor(() => expect(reviews).toHaveBeenCalledTimes(5))
  await screen.findByText('Архивная редакция')
  setText('другой')
  expect(reviews).toHaveBeenCalledTimes(5)
  expect(post).not.toHaveBeenCalled()
  click('К результатам поиска')
  expect(screen.queryByText('Архивная редакция')).toBeNull()
})

test('оценка доступна в выдаче и карточке, возврат сохраняет значение', async () => {
  post.mockResolvedValueOnce(Response.json({ ...result, capabilities: { feedback: true }, items: [entry,
    { ...entry, key: 'other', position: { ...position, id: '19' } }] }))
  show()
  click('По смыслу')
  search()
  await screen.findByText('Моя оценка')
  click('Приоритетная')
  await screen.findByText('Решение сохранено')
  fireEvent.click(screen.getByText('Открыть позицию'))
  expect(button('Приоритетная').getAttribute('aria-pressed')).toBe('true')
  click('Подходит')
  await screen.findByText('Решение сохранено')
  click('Вернуться в поиск')
  expect(button('Подходит').getAttribute('aria-pressed')).toBe('true')
})

test('отложенный ответ журнала после закрытия не меняет список', async () => {
  let finish!: (data: Response) => void
  reviews.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  show()
  click('По смыслу')
  setText('Сети')
  click('Мои оценки')
  await waitFor(() => expect(reviews).toHaveBeenCalledTimes(1))
  click('К результатам поиска')
  expect(reviews.mock.calls[0][0].signal.aborted).toBe(true)
  finish(Response.json({items:[entry], page:1}))
  await waitFor(() => expect(screen.queryByText('Моя оценка')).toBeNull())
})

test('сравнение не меняет правила, скрывает подсказки и сообщает о сбоях', async () => {
  show('?q=тепло&profile=schemes&sort=dateAsc&year=2027')
  fireEvent.click(await screen.findByRole('button', { name: 'По профилю' }))
  click('Пример запроса')
  const rows = [{ key: 'a', title }, { key: 'b', title: 'Поставка энергии' }]
  post.mockResolvedValueOnce(Response.json({ methods: { M1: [], M2: rows, M3: rows }, unavailable: ['M4'] }))
  click('Сравнить режимы')
  expect(await screen.findByText('M4 недоступен')).toBeTruthy()
  expect(body().baseline).toEqual({ q: 'тепло', profile: 'schemes', sort: 'dateAsc', filters: { year: '2027' } })
  expect(screen.getAllByText('Не найдено')).toHaveLength(2)
  click('Методы ВКР')
  expect(screen.getByText(/M6 ·/)).toBeTruthy()
  click('Слепая оценка')
  expect(screen.getAllByRole('article')).toHaveLength(2)
  expect(screen.queryByRole('table')).toBeNull()
  click('Закрыть сравнение')
  click('Очистить')
  click('Пример запроса')
  post.mockResolvedValueOnce(Response.json({ methods: { M2: [] }, unavailable: ['M1'] }))
  click('Сравнить режимы')
  expect(await screen.findByText(/Нет позиций для сравнения/)).toBeTruthy()
  expect(body(1).baseline).toBeUndefined()
  post.mockRejectedValueOnce(new Error('Ошибка сравнения'))
  click('Сравнить режимы')
  expect(await screen.findByRole('alert')).toBeTruthy()
})

test('отмена сравнения отбрасывает запоздалый результат и ошибку', async () => {
  show()
  fireEvent.click(await screen.findByRole('button', { name: 'По смыслу' }))
  click('Пример запроса')
  for (const n of [1,2]) {
    let finish!: () => void
    post.mockImplementationOnce(() => new Promise((resolve, reject) => {
      finish = () => n === 1 ? resolve(Response.json({ methods: {}, unavailable: [] })) : reject(new Error('Поздний ответ'))
    }))
    click('Сравнить режимы')
    await waitFor(() => expect(post).toHaveBeenCalledTimes(n))
    click('Отменить')
    finish()
    await new Promise(resolve => setTimeout(resolve, 0))
    expect(screen.queryByRole('alert')).toBeNull()
    expect(screen.queryByRole('region', { name: 'Сравнение мест' })).toBeNull()
  }
})

test.each(['M5','M6'])('%s показывает место, признаки и версию без баллов и мнимых вкладов', async method => {
  const versions = { ...result.versions, scoring:method, candidateId:'model123', preferences:'synthetic-1' }
  const features = [.8,.4,.6,1,1,1,1,0,1,2026,0,0,1,'71']
  if (method === 'M6') features.push(.6,-.4)
  const factors = [{ code:'L', applicable:true, explanation:'Совпадающие слова', contribution:null,
    fragments:[{ start:0,end:13,text:title.slice(0,13) }] }]
  post.mockResolvedValueOnce(Response.json({ ...result, effectiveMode:method, configuredMethod:method, versions,
    items:[{ ...result.items[0], score:null, factors, features }] }))
  show('?profile=schemes')
  click('По профилю')
  click('Пример запроса')
  click('Найти')
  const status = await screen.findByRole('region',{name:'Метод ранжирования'})
  expect(status.textContent).toContain(method)
  expect(status.textContent).toContain('model123')
  expect(screen.getByText('Место 1')).toBeTruthy()
  expect(screen.queryByText(/\/ 100/)).toBeNull()
  expect(screen.queryByRole('meter')).toBeNull()
  expect(document.querySelector('mark')?.textContent).toBe(title.slice(0,13))
  expect(screen.getByText(/Сумма отсутствует/)).toBeTruthy()
  expect(screen.queryByText(/Сходство с подходящими/)!==null).toBe(method === 'M6')
  post.mockResolvedValueOnce(Response.json({ ...result, effectiveMode:'M3', configuredMethod:method,
    fallbackReason:'model_unavailable', versions:{ ...versions, scoring:'hybrid-1',candidateId:null } }))
  click('Найти')
  await screen.findByText(/Обученная версия недоступна/)
  expect(screen.getByText(/84 \/ 100/)).toBeTruthy()
  expect(status.textContent).not.toContain('model123')
})
