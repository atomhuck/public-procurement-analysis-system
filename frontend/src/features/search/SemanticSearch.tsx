import { useEffect, useRef, useState } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { api, money, date, useApi, type Profile, type Position, type Filters, type CatalogResult } from '../../api/client'
import { fields, draftFrom } from '../../api/catalogFilters'
import { Profiles } from '../../components/CatalogFilters'
import { SearchStatus, type Coverage } from './SearchStatus'
import { ScoreBreakdown, type Factor } from './ScoreBreakdown'
import { FeedbackControls } from './FeedbackControls'
import type { Feedback } from './useFeedback'
import { ReviewQueue, type ReviewQuery } from './ReviewQueue'
import { BoostFeatures, boosted, CoverageLine, ModelStatus, ProfileMethod, type ModelVersions } from './ModelStatus'
import { ComparisonPanel, type Comparison } from './ComparisonPanel'
import './search.css'

const example = 'Разработка и актуализация схем теплоснабжения муниципальных образований'
const hard = ['planYear', 'year', 'minAmount', 'maxAmount', 'customerId', 'okpdPrefix', 'exclude']
type Mode = 'semantic' | 'hybrid'
type Request = { mode: Mode; query: string; profile?: string; filters: Filters; page: number; snapshot?: string }
type Hit = {
  key: string; rank: number; score: number | null; position: Position & { fetched: string; detected?: string }
  features?: (number|string)[]
  factors: Factor[]; feedback: Feedback | null; contextToken: string | null
}
type Result = {
  page: number; items: Hit[]; hasNext: boolean; snapshot: string; effectiveMode: string; configuredMethod: string
  capabilities: { feedback: boolean }
  versions: ModelVersions & { encoder: string }; fallbackReason: string | null
  summary: CatalogResult['summary']; coverage: Coverage; warnings: string[]
}
type View = { request: Request; result: Result }
type Draft = { text: string; filters: Filters }

// Единственная закладка в памяти вкладки. Запрос и результаты не попадают в URL или localStorage.
let last: { key: string; mode: Mode; draft: Draft; view?: View; selected?: string } | undefined
export function PositionDecision({ id, source }: { id: string; source: string }) {
  const hit = last?.key === source ? last.view?.result.items.find(h => h.position.id === id) : undefined
  if (!hit?.contextToken || !hit.feedback) return null
  return <FeedbackControls key={hit.contextToken} id={id} token={hit.contextToken} feedback={hit.feedback}
    change={next => { hit.feedback = next }} />
}

export function returnToRules(key: string, params: URLSearchParams) {
  if (last?.key !== key) return
  const draft = last.draft.filters
  const next = new URLSearchParams(params)
  for (const k of hard) {
    if (draft[k]) next.set(k, draft[k])
    else next.delete(k)
  }
  if (next.toString() !== params.toString()) {
    next.delete('page')
    return next
  }
}

export function previousSearch(key: string) {
  return last?.key === key ? { key, kind: last.mode } : undefined
}

export function SemanticSearch({ rules, mode }: { rules: () => void; mode: Mode }) {
  const url = useLocation()
  const saved = last?.key === url.key ? last : undefined
  const [draft, change] = useState<Draft>(() => saved?.draft ?? {
    text: '', filters: draftFrom(new URLSearchParams(url.search)),
  })
  const [view, show] = useState<View | undefined>(saved?.mode === mode ? saved.view : undefined)
  const [selected, select] = useState(saved?.selected)
  const [error, fail] = useState<{ message: string; retry?: Request; conflict?: boolean }>()
  const [reviews, review] = useState<ReviewQuery>()
  const [comparison, compare] = useState<Comparison & { profile?: string }>()
  const profiles = useApi<Profile[]>(mode === 'hybrid' ? '/profiles' : '')
  const [busy, wait] = useState(false)
  const pending = useRef<AbortController | null>(null)
  useEffect(() => {
    last = { key: url.key, mode, draft, view, selected }
  }, [url.key, mode, draft, view, selected])
  useEffect(() => () => pending.current?.abort(), [])

  function cancel() {
    pending.current?.abort()
    wait(false)
    fail(undefined)
  }
  async function run(request: Request) {
    cancel()
    const job = new AbortController()
    pending.current = job
    wait(true)
    try {
      const result = await api<Result>('/search', 'POST', request, {}, job.signal)
      if (job.signal.aborted) return
      show({ request, result })
      select(result.items[0]?.key)
    } catch (e) {
      if (!job.signal.aborted) {
        const problem = e as Error & { status?: number }
        fail({ message: problem.message, retry: request, conflict: problem.status === 409 })
      }
    } finally {
      if (!job.signal.aborted) wait(false)
    }
  }
  async function compareModes(query: string, filters: Filters) {
    cancel()
    const job = new AbortController()
    pending.current = job
    wait(true)
    const { q = '', profile = '' } = draft.filters
    const sort = new URLSearchParams(url.search).get('sort') || 'dateDesc'
    const baseline = q || profile ? { q, profile, sort, filters } : undefined
    try {
      const data = await api<Comparison>('/search/compare', 'POST',
        { query, profile, filters, mode, baseline }, {}, job.signal)
      if (!job.signal.aborted) compare({ ...data, profile })
    } catch (e) {
      if (!job.signal.aborted) fail({ message: (e as Error).message })
    } finally {
      if (!job.signal.aborted) wait(false)
    }
  }
  function submit(queue = false, comparing = false) {
    compare(undefined)
    const query = draft.text.trim()
    if (!query) {
      cancel()
      fail({ message: 'Введите запрос или выберите пример.' })
      return
    }
    const filters = Object.fromEntries(Object.entries(draft.filters).filter(([k,v]) => hard.includes(k) && v.trim()))
    review(queue ? { query, filters, profile: draft.filters.profile } : undefined)
    if (comparing) return void compareModes(query, filters)
    if (queue) {
      cancel()
      return
    }
    void run({ mode, query, profile: draft.filters.profile, filters, page: 1 })
  }
  const set = (key: string, value: string) => change({ ...draft, filters: { ...draft.filters, [key]: value } })
  const retry = error?.retry
  const { result, request } = view ?? {}
  const ranked = boosted(result?.effectiveMode)
  const profileName = (id?: string) => profiles.data?.find(p => p.id === id)?.name ?? id
  return (
    <section className="semantic">
      <h1>{mode === 'hybrid' ? 'Поиск по профилю' : 'Поиск по смыслу'}</h1>
      <p>Опишите нужную работу своими словами. Модель сравнит запрос с названиями закупок.</p>
      <form onSubmit={e => { e.preventDefault(); submit() }}>
        <div id="lookup">
          <input type="search" aria-label={mode === 'hybrid' ? 'Запрос по профилю' : 'Запрос по смыслу'} placeholder="Например, обновление схем отопления"
            maxLength={500} value={draft.text} onChange={e => change({ ...draft, text: e.target.value })} />
          <button className="primary">Найти</button>
        </div>
        <div className="options">
          <button type="button" onClick={() => change({ ...draft, text: example })}>Пример запроса</button>
          <button type="button" onClick={() => { cancel(); review(undefined); compare(undefined); change({ text: '', filters: {} }); show(undefined) }}>Очистить</button>
          <button type="button" onClick={() => submit(true)}>Мои оценки</button>
          <button type="button" onClick={() => submit(false, true)}>Сравнить режимы</button>
          {busy && <button type="button" onClick={cancel}>Отменить</button>}
        </div>
        {mode === 'hybrid' && <div className="profileChoice">
          <Profiles value={draft.filters.profile || ''} change={v => set('profile', v)} />
          <div>
            <ProfileMethod profile={draft.filters.profile} />
            Направление влияет на порядок. Позиции без совпадений остаются в списке. Предпочтения ОКПД2 учебные.
          </div>
        </div>}
        <details>
          <summary>Условия отбора · {hard.filter(k => draft.filters[k]).length}</summary>
          <div className="conditions">
            {mode === 'semantic' && <Profiles value={draft.filters.profile || ''} change={v => set('profile', v)} />}
            {hard.map(k => <label key={k}>{fields[k]}
              <input value={draft.filters[k] || ''} maxLength={160} onChange={e => set(k, e.target.value)} />
            </label>)}
          </div>
          <p>Обязательные слова и сортировка действуют только в поиске по правилам. Исключения и выбранный префикс обязательны во всех режимах.</p>
        </details>
      </form>
      <SearchStatus />
      {busy && <p role="status">Ищем похожие названия…</p>}
      {error && <div className="notice" role="alert">
        <p>{error.message}</p>
        <div className="options">
          {retry && (error.conflict ?
            <button onClick={() => run({ ...retry, page: 1, snapshot: undefined })}>Обновить с первой страницы</button> :
            <button onClick={() => run(retry)}>Повторить поиск</button>)}
          <button onClick={rules}>Перейти к правилам</button>
        </div>
      </div>}
      {reviews && <ReviewQueue request={reviews}
        close={() => review(undefined)} />}
      {comparison && <ComparisonPanel data={comparison} profileName={profileName(comparison.profile)} close={() => compare(undefined)} />}
      {!comparison && !reviews && result && request && <>
        <h2>{error ? 'Предыдущая выдача' : 'Результаты'} · «{request.query}»</h2>
        <div className="caption">{Object.entries(request.filters).map(([k,v]) => fields[k] + ' · ' + v).join('　')}</div>
        {result.warnings.map(w => <p className="notice" key={w}>{w}</p>)}
        <section className="panel" aria-label="Сводка по отбору">
          <CoverageLine coverage={result.coverage} />
          <strong>Заказчиков {result.summary.customers}</strong>
          <div>Финансирование · {result.summary.positions === result.summary.missing ? 'Не указано' : money(result.summary.total)}
            {' · '}Без суммы {result.summary.missing}</div>
          <div className="caption">{ranked ? 'CatBoost определяет место позиции по признакам закупки.' : mode === 'semantic'
            ? 'M2 · Баллы показывают сходство названий. Чем больше балл, тем ближе смысл.'
            : 'Баллы учитывают смысл, слова и доступные признаки профиля. Это не вероятность.'}</div>
          {mode === 'hybrid' && <ModelStatus method={result.effectiveMode}
            profileName={profileName(request.profile)} configured={result.configuredMethod}
            fallback={result.fallbackReason} versions={result.versions} />}
        </section>
        {!result.items.length && <p>{result.coverage.eligible ? 'Ожидаем индексацию позиций.' : 'По этим условиям позиций нет.'}</p>}
        <div className="table">
          {result.items.map(({ key, position: p, rank, score, factors, features, contextToken, feedback }) =>
            <article key={key} className="hit">
              <div className="line">
                <span><strong>{ranked ? 'Место ' : '№ '}{rank}</strong> · {p.customerName}</span>
                {!ranked && score != null && <b className="score">{score} / 100</b>}
              </div>
              <button aria-expanded={key === selected} onClick={() => select(key)}>{p.title}</button>
              <div>Год плана · {p.planYear}　 Год позиции · {p.plannedYear ?? 'Не указан'}　 {money(p.amount)}</div>
              {key === selected && <div className="detail">
                <h3>Почему в выдаче</h3>
                <ScoreBreakdown title={p.title} factors={factors} ranked={ranked} />
                {ranked && <BoostFeatures method={result.effectiveMode} values={features} />}
                <p className="caption">Версия E5 · {result.versions.encoder.slice(0,12)}</p>
                {result.capabilities.feedback && feedback && contextToken &&
                  <FeedbackControls key={contextToken} id={p.id} feedback={feedback} token={contextToken}
                    change={next => show({ request, result: { ...result, items: result.items.map(item =>
                      item.key === key ? { ...item, feedback: next } : item) } })} />}
                <h3>Заказчик</h3>
                <p>{p.customerName} · ИНН {p.inn || 'не указан'}</p>
                <h3>План и позиция</h3>
                <p>План {p.planNumber} · Ред. {p.version} · Позиция {p.number}</p>
                <p>ИКЗ {p.ikz}</p>
                <p>ОКПД2 · {typeof p.codes === 'string' ? p.codes : Object.keys(p.codes || {}).join(', ') || 'Не указан'}</p>
                <h3>Платежи</h3>
                {Object.entries(p.payments || {}).map(([period, amount]) =>
                  <p key={period}>{period === 'later' ? 'Следующие годы' : period} · {money(amount)}</p>)}
                {!Object.keys(p.payments || {}).length && <p>Периоды не указаны</p>}
                <h3>История</h3>
                <p>Обнаружено · {date(p.detected)} · История редакций доступна в позиции</p>
                <h3>Источник</h3>
                <p>Опубликовано · {date(p.published)}　 Загружено · {date(p.fetched)}</p>
                <div className="options">
                  <Link to={'/positions/' + p.id} state={{ from: '/' + url.search, searchKey: url.key }}>Открыть позицию</Link>
                  {p.printUrl && <a href={p.printUrl} rel="noreferrer" target="_blank">Печатная форма ↗</a>}
                  <a href={p.cardUrl} rel="noreferrer" target="_blank">Карточка ЕИС ↗</a>
                </div>
              </div>}
            </article>)}
        </div>
        <nav className="pager" aria-label="Страницы поиска">
          {result.page > 1 && <button onClick={() => run({ ...request, page: result.page-1, snapshot: result.snapshot })}>Назад</button>}
          Страница {result.page}
          {result.hasNext && <button onClick={() => run({ ...request, page: result.page+1, snapshot: result.snapshot })}>Далее</button>}
        </nav>
      </>}
    </section>
  )
}
