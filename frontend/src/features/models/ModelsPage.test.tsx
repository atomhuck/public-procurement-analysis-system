import { afterEach, beforeEach, expect, test, vi, type Mock } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import App from '../../App'
import ModelsPage from './ModelsPage'
import { History, Measures } from './Reports'
import { ConfirmSwitch } from './ConfirmSwitch'
import type { Details, Entry, Evidence, Intent, Run, Version } from './model'

const time = '2026-10-04T08:00:00Z'
const later = (ms = 120000) => new Date(Date.now()+ms).toISOString()
const source = {profile:'schemes', revision:1, method:'M3', candidateId:null, activated:null,
  positive:40, negative:35, priority:2, deferred:4}
const candidate: Version = {candidateId:'v6', method:'M6', state:'ready', origin:'expert', cutoff:time,
  reportId:'r6', result:'ready', previous:false}
const run: Run = {runId:'training-1', datasetId:'d1', method:'all', stage:'training', progress:{}, reason:null,
  createdAt:time, updatedAt:time}
const proof: Evidence = {
  positive:40, negative:36, customers:7, parity:true,
  metrics:{ndcg:.77, recall:.81}, formula:{ndcg:.69, recall:.8}, active:{ndcg:.75, recall:.82},
  performance:{positions:100000, attempts:20, withinTwoSeconds:19},
}
const entry: Entry = {revision:2, previousId:null, candidateId:'v6', action:'activate', result:'applied',
  actor:'owner', reason:null, recordedAt:time}
const issued = (): Intent => ({profile:'schemes', method:'M6', revision:1, previousId:null,
  candidateId:'v6', action:'activate', intentId:'opaque', permission:'single-use', expiresAt:later()})

let detail: Details
let records: Entry[]
let auth: Mock<(method:string, options:RequestInit) => Promise<Response>>
let change: Mock<(path:string, body:Record<string,string>, headers:Record<string,string>) => Promise<Response>>
let read: Mock<(key:string, signal:RequestInit['signal']) => Promise<Response>>
const error = (status: number) => Response.json({message:'Ошибка чтения'},{status})
const button = (name:string) => screen.getByRole('button',{name}) as HTMLButtonElement
const click = (name:string) => fireEvent.click(button(name))
const choose = (label:string, value:string) => fireEvent.change(screen.getByLabelText(label),{target:{value}})
const until = (name:string) => screen.findByRole('button',{name})

beforeEach(() => {
  records = []
  detail = {
    configured:true, owner:true, expiresAt:later(), profiles:[{...source}],
    datasets:[{datasetId:'d1', origin:'expert', cutoff:time, groups:6, newDecisions:3},
      {datasetId:'d2', origin:'synthetic', cutoff:time, groups:1}], runs:[], versions:[{...candidate}],
  }
  Object.assign(HTMLDialogElement.prototype,{
    showModal(this: HTMLDialogElement) { this.open = true },
    close(this: HTMLDialogElement) { this.open = false },
  })
  vi.stubGlobal('scrollTo', vi.fn())
  vi.stubGlobal('matchMedia', () => ({ matches:false, addEventListener() {}, removeEventListener() {} }))
  auth = vi.fn(async (method:string) => {
    detail.owner = method === 'POST'
    return detail.owner ? Response.json({expiresAt:later()}) : new Response(null,{status:204})
  })
  read = vi.fn(async (key:string) => Response.json(key === 'geo' ?
    {...detail, profiles:[{...source, profile:'geo'}], versions:[], datasets:[]} : detail))
  change = vi.fn(async (path:string, body:Record<string,string>) => {
    if (path === 'runs') {
      detail.runs = [{ ...run, ...body }]
      return Response.json({runId:run.runId,stage:'queued'},{status:202})
    }
    const current = detail.profiles[0]
    if (path === 'intents') return Response.json({...issued(), ...body, revision:current.revision,
      previousId:current.candidateId, method:body.candidateId ? 'M6' : 'M3'})
    if (path === 'confirm') {
      const previousId = current.candidateId
      const candidateId = previousId ? null : 'v6'
      const revision = current.revision+1
      detail.profiles[0] = {...current, candidateId, revision, activated:time, method:candidateId ? 'M6' : 'M3'}
      detail.versions[0] = {...candidate, previous:!candidateId, state:candidateId ? 'active' : 'retired'}
      records.unshift({...entry, previousId, candidateId, revision, action:previousId ? 'disable' : 'activate'})
      return Response.json({state:'consumed',revision,candidateId})
    }
    return Response.json({state:'cancelled'})
  })
  vi.stubGlobal('fetch', vi.fn(async (url:string, options:RequestInit) => {
    const path = url.slice('/api/v1/'.length)
    const headers = options.headers as Record<string,string>
    if (path === 'csrf') return Response.json({token:'csrf'})
    if (path === 'profiles') return Response.json([{id:'schemes',name:'Схемы и программы'},{id:'geo',name:'Геодезия'}])
    if (path === 'search/status') return Response.json({state:'ready', eligible:5,indexed:5,pending:0,failed:0,years:[]})
    if (path === 'notifications/unread-count') return Response.json({unread:2})
    if (path === 'models/owner-session') return auth(options.method!, options)
    if (path === 'models/profiles') return Response.json({
      owner:detail.owner, configured:detail.configured, expiresAt:detail.owner ? detail.expiresAt : undefined,
      profiles:[detail.profiles[0],{...source, profile:'geo'}] })
    if (path.includes('/history')) return Response.json(path.includes('?before=') ? [] : records)
    if (path.startsWith('models/candidates/')) return Response.json(path.endsWith('/v6') ? proof : {})
    if (path.startsWith('models/profiles/')) {
      if (options.method === 'GET') return read(path.split('/')[2], options.signal)
      return change(path.split('/')[3],JSON.parse(options.body as string),headers)
    }
    throw new Error('Вне раздела')
  }))
})
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})
const show = () => render(<MemoryRouter><ModelsPage /></MemoryRouter>)

test('навигация ведёт к обзору, роль в URL ничего не открывает, без настройки есть инструкция', async () => {
  detail.owner = false
  detail.configured = false
  render(<MemoryRouter initialEntries={['/models?role=owner&profile=alien']}><App /></MemoryRouter>)
  await screen.findByText(/Владелец не настроен/)
  expect(screen.getByRole('link',{name:'Модели'}).getAttribute('aria-current')).toBe('page')
  expect(screen.getAllByRole('option')).toHaveLength(2)
  choose('Профиль','geo')
  expect(screen.getByRole('region',{name:'В поиске'}).textContent).toContain('Геодезия')
  expect(screen.queryByText('Войти')).toBeNull()
  expect(screen.queryByText('Запустить обучение')).toBeNull()
  expect(read).not.toHaveBeenCalled()
})

test('секрет отправляется с CSRF, отказы не открывают управление, выход скрывает данные', async () => {
  detail.owner = false
  auth.mockResolvedValueOnce(error(403)).mockResolvedValueOnce(error(429))
  show()
  for (const warning of ['Проверьте секрет','Слишком много попыток',null]) {
    const input = await screen.findByLabelText('Секрет владельца') as HTMLInputElement
    fireEvent.change(input,{target:{value:'local-credential'}})
    click('Войти')
    expect(input.value).toBe('')
    if (warning) {
      await waitFor(() => expect(screen.getByRole('alert').textContent).toContain(warning))
      expect(read).not.toHaveBeenCalled()
    }
  }
  await until('Включить M6')
  expect(auth.mock.calls[0][1].headers).toMatchObject({'X-CSRF-Token':'csrf'})
  expect(JSON.parse(auth.mock.calls[0][1].body as string)).toEqual({secret:'local-credential'})
  expect(document.body.textContent).not.toContain('local-credential')
  click('Выйти')
  await until('Войти')
  expect(screen.queryByText('Версии и проверка качества')).toBeNull()
  expect(auth.mock.calls.at(-1)?.[0]).toBe('DELETE')
})

test('только отдельное согласие, возврат фокуса после Escape, отключение и откат с проверкой ревизий', async () => {
  show()
  const trigger = await until('Включить M6')
  trigger.focus()
  click('Включить M6')
  const dialog = await screen.findByRole('dialog')
  expect(document.activeElement).toBe(button('Отмена'))
  expect(within(dialog).getByText(/Подписки не изменятся/)).toBeTruthy()
  expect(dialog.textContent).toContain('+0,08')
  expect(change.mock.calls).toHaveLength(1)
  expect(change.mock.calls[0][1]).toEqual({action:'activate',candidateId:'v6',reportId:'r6'})
  expect(document.body.textContent).not.toContain('single-use')
  fireEvent(dialog, new Event('cancel',{cancelable:true}))
  await screen.findByText('Смена версии отменена.')
  expect(document.activeElement).toBe(trigger)
  expect(change.mock.calls[1][1]).toEqual({intentId:'opaque'})
  click('Включить M6')
  fireEvent.click(await screen.findByRole('dialog'))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  click('Включить M6')
  fireEvent.click(await until('Отмена'))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(records).toHaveLength(0)
  for (const [command, label] of [['Включить M6','включение M6'],
    ['Отключить и вернуть M3','отключение'], ['Вернуть предыдущую версию M6','возврат M6']]) {
    fireEvent.click(await until(command))
    const confirm = await until('Подтвердить ' + label)
    const rev = detail.profiles[0].revision
    expect(records).toHaveLength(rev-1)
    fireEvent.click(confirm)
    fireEvent.click(confirm)
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(change.mock.calls.at(-1)?.slice(0,2)).toEqual(['confirm',{intentId:'opaque',permission:'single-use'}])
    expect(change.mock.calls.at(-1)?.[2]['If-Match']).toBe(String(rev))
    expect(records).toHaveLength(rev)
  }
  const keys = change.mock.calls.map(c=>c[2]['Idempotency-Key'])
  expect(new Set(keys).size).toBe(keys.length)
  expect(keys.every(key=>/^[a-f0-9-]{36}$/.test(key))).toBe(true)
  expect(change.mock.calls.at(-4)?.[1]).toEqual({action:'disable',candidateId:null,reportId:null})
  expect(change.mock.calls.at(-2)?.[1]).toEqual({action:'rollback',candidateId:'v6',reportId:'r6'})
  await screen.findByText('Отключение · Применено')
})

test('конфликт, отсутствие разрешения при повторе, потеря сети и окончание сессии обновляют состояние', async () => {
  show()
  fireEvent.click(await until('Включить M6'))
  await screen.findByRole('dialog')
  change.mockResolvedValueOnce(error(409))
  fireEvent.click(await until('Подтвердить включение M6'))
  await screen.findByText(/Обновите решение/)
  expect(records.length).toBe(0)
  change.mockResolvedValueOnce(Response.json({intentId:'opaque'}))
  click('Включить M6')
  await screen.findByText(/Обновите решение/)
  expect(screen.queryByRole('dialog')).toBeNull()
  change.mockRejectedValueOnce(new Error('offline'))
  click('Включить M6')
  await screen.findByText(/Не удалось получить подтверждение/)
  detail.owner = false
  change.mockResolvedValueOnce(error(403))
  click('Включить M6')
  await until('Войти')
  expect(screen.getByText(/Сессия владельца завершена/)).toBeTruthy()
  expect(screen.queryByText('Включить M6')).toBeNull()
})

test('по истечении времени намерение закрывается без отправки команды', async () => {
  change.mockImplementationOnce(async () => Response.json({...issued(), expiresAt:later(150)}))
  show()
  fireEvent.click(await until('Включить M6'))
  await screen.findByRole('dialog')
  await screen.findByText(/Время подтверждения истекло/)
  expect(change.mock.calls).toHaveLength(1)
  expect(screen.queryByRole('dialog')).toBeNull()
})

test('закрывшееся окно не подтверждает просроченную смену даже до выполнения таймера', () => {
  const trigger = document.createElement('button')
  const finish = vi.fn()
  const intent = {...issued(), expiresAt:later(-1)}
  const review = {intent, trigger, name:'Схемы', currentMethod:'M3'}
  const {rerender} = render(<ConfirmSwitch review={review} busy finish={finish}/>)
  rerender(<ConfirmSwitch review={review} busy={false} finish={finish}/>)
  click('Подтвердить включение M6')
  expect(finish).toHaveBeenCalledWith('expired')
})

test('обучение ограничено одним запуском, при возврате видны результат и причина нехватки данных', async () => {
  show()
  await until('Запустить обучение')
  choose('Метод обучения','M5')
  choose('Срез для обучения','d2')
  expect(screen.getByText(/Для допуска нужно не менее/)).toBeTruthy()
  click('Запустить обучение')
  click('Запустить обучение')
  await screen.findByText('Идёт обучение')
  expect(change).toHaveBeenCalledTimes(1)
  expect(change.mock.calls[0][1]).toEqual({datasetId:'d2', method:'M5'})
  expect(button('Запустить обучение').disabled).toBe(true)
  detail.runs = [{...run,stage:'insufficient',reason:'few_labels',progress:{M4:'draft',M5:'failed'}}]
  fireEvent(document,new Event('visibilitychange'))
  await screen.findByText('Недостаточно данных')
  expect(screen.getByText('M5 · Ошибка обучения')).toBeTruthy()
  expect(screen.getByText(/Добавьте подходящие/)).toBeTruthy()
  expect(button('Запустить обучение').disabled).toBe(false)
  choose('Профиль','geo')
  await screen.findByText(/Нет доступных срезов/)
  expect(screen.getByText(/Обученных версий пока нет/)).toBeTruthy()
  expect(screen.queryByText('Включить M6')).toBeNull()
})

test('опрос работающего задания заканчивается на последней стадии', async () => {
  detail.runs = [run]
  detail.expiresAt = undefined
  show()
  await screen.findByText('Идёт обучение')
  detail.runs[0].stage = 'finished'
  await screen.findByText('Проверка завершена',{}, {timeout:4000})
  expect(read).toHaveBeenCalledTimes(2)
})

test('восстановление после ошибки чтения и отзыва прав на другой вкладке', async () => {
  read.mockResolvedValueOnce(error(503))
  show()
  fireEvent.click(await until('Повторить'))
  await until('Включить M6')
  detail.owner = false
  fireEvent(document,new Event('visibilitychange'))
  await until('Войти')
  expect(screen.queryByText('Включить M6')).toBeNull()
})

test('последний ответ другой темы исключён при быстрой смене профиля', async () => {
  let finish!: (value: Response) => void
  read.mockImplementationOnce(() => new Promise(resolve => {finish = resolve}))
  show()
  await waitFor(() => expect(read).toHaveBeenCalledTimes(1))
  choose('Профиль','geo')
  await screen.findByText(/Нет доступных срезов/)
  expect(read.mock.calls[0][1]?.aborted).toBe(true)
  finish(Response.json(detail))
  await waitFor(() => expect(screen.queryByText('Включить M6')).toBeNull())
})

test('истечение срока локальной авторизации удаляет частные данные', async () => {
  detail.expiresAt = later(300)
  show()
  await until('Включить M6')
  detail.owner = false
  await until('Войти')
  expect(screen.queryByText('Включить M6')).toBeNull()
})

test('отрицательные, архивные и учебные результаты не порождают действий', async () => {
  detail.versions = [
    {...candidate, candidateId:'bad', result:'quality', state:'rejected'},
    {...candidate, candidateId:'teaching', origin:'synthetic'},
    {...candidate, candidateId:'old', state:'retired'},
    {...candidate, candidateId:'revoked', previous:true, state:'blocked', result:null, reportId:null},
  ]
  show()
  await screen.findAllByText('Нет замера скорости.')
  expect(screen.getByText(/Не пройдены пороги качества/)).toBeTruthy()
  expect(screen.queryByRole('button',{name:/Включить|Вернуть предыдущую/})).toBeNull()
  expect(change).not.toHaveBeenCalled()
})

test('пропуски метрик не считаются нулями, несовпадение порядка видно', () => {
  render(<Measures data={{...proof, parity:false, formula:null, active:null}}/>)
  expect(screen.getByText(/расходится с эталоном/)).toBeTruthy()
  expect(screen.getAllByText(/Δ к M3 · Нет замера/)).toHaveLength(2)
})

test('история · граница по ревизии, роль системы и безопасная причина', async () => {
  records = Array.from({length:25},(_,i)=>({...entry, revision:25-i, candidateId:null, previousId:'v6',
    action:'block', result:'denied', actor:'system', reason:'untrusted-file-path'}))
  render(<History profile="schemes" name="Схемы" revision={25} versions={[candidate]} />)
  await until('Старые записи')
  expect(screen.getAllByText(/Блокировка · Отклонено/)).toHaveLength(25)
  expect(document.body.textContent).not.toContain('untrusted-file-path')
  click('Старые записи')
  await until('Новые записи')
  expect(screen.queryByText('Старые записи')).toBeNull()
  click('Новые записи')
  await until('Старые записи')
})
