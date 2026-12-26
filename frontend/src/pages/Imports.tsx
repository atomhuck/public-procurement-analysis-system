import { useEffect, useState } from 'react'
import { Link, useParams, useSearchParams } from 'react-router-dom'
import { date, useApi, type Page, type Filters } from '../api/client'
import { Title, Back, State, Pager } from '../App'

type Run = {
  id: string
  status: string
  started: string
  finished: string
  mode: string
  years: string
  pages: number
  processed: number
  expected: number | null
  found: number
  pending: number
  discoveryWarning: string
  note: string
}
type Scope = Run & {
  planYear: number
  reason: string
  complete: boolean
  skipped: number
  errors: number
  quarantined: number
}
type Receipt = {
  deliveryId: string
  planNumber: string
  planYear: number
  version: number
  messageType: string
  status: string
  provider: string
  attempts: number
  reason: string
  received: string
  failures: number
}
type Detail = Run & {
  registry?: (Run & { pass: number; minimum: number | null; planYear: number; warning: string | null })[]
  receipts: Receipt[]
  scopes: Scope[]
  documents: {
    id: string
    planNumber: string
    version: number
    outcome: string
    note: string
    provider: string
  }[]
}
type Journal = Page<Run> & {
  source: { blocked: boolean }
  schedule: { localDay: string; status: string }[]
  coverage: {
    planYear: number
    state: string
    lastComplete: string
    lastLoaded: string
    lastPartial: string
  }[]
}
const labels: Filters = {
  eis: 'ЕИС',
  demo: 'Демонстрация',
  other: 'Другой канал',
  revisionSeen: 'Наблюдение',
  snapshot: 'Редакция',
  scopeClosed: 'Итог года',
  failed: 'Попытки исчерпаны',
  pending: 'Ожидание',
  retry: 'Повтор',
  done: 'Обработано',
  running: 'Идёт сбор',
  ok: 'Готово',
  partial: 'Частично',
  error: 'Ошибка',
  added: 'Добавлен',
  updated: 'Обновлён',
  skipped: 'Пропущен',
  quarantine: 'На проверке',
  discover: 'Поиск',
  file: 'Из файла',
  plan: 'По номеру',
}

/** Один отложенный запрос только для продолжающегося обхода. */
function useJournal<T>(path: string, active: (data: T) => boolean) {
  const [revision, update] = useState(0)
  const state = useApi<T>(path, revision)
  const running = state.data && active(state.data)
  useEffect(() => {
    if (!running) return
    const id = setTimeout(() => update((x) => x + 1), 10000)
    return () => clearTimeout(id)
  }, [running, state.data])
  return state
}

export default function Imports() {
  const [params] = useSearchParams()
  const { data, error } = useJournal<Journal>('/imports?' + params, (x) =>
    x.items.some((i) => i.status === 'running'),
  )
  if (!data) return <State error={error} />
  return (
    <>
      <Title>Загрузки</Title>
      {data.source.blocked && <p role="alert">Сбор остановлен. Нужна проверка оператора.</p>}
      <section className="grid">
        {data.coverage.map((c) => (
          <article key={c.planYear} className="panel">
            <h2>
              {c.planYear} · {c.state === 'ready' ? 'Наблюдение' : 'Наполнение'}
            </h2>
            <p>Полная проверка · {date(c.lastComplete)}</p>
            <p>Частичная · {date(c.lastPartial)}</p>
            <p>Загрузка формы · {date(c.lastLoaded)}</p>
          </article>
        ))}
      </section>
      <h2>Журнал</h2>
      {data.schedule.map((s) => (
        <p key={s.localDay}>
          Расписание · {s.localDay} · {labels[s.status]}
        </p>
      ))}
      {data.items.map((r) => (
        <article className="panel" key={r.id}>
          <Link to={'/imports/' + r.id}>
            Запуск № {r.id} · {labels[r.mode]} · {date(r.started)}
          </Link>
          <p>
            {labels[r.status]} · {r.years} · Страниц {r.pages} · Найдено {r.found} · Обработано {r.processed}{' '}
            из {r.expected ?? 'неизвестного числа'} · Ожидают {r.pending}
          </p>
          {r.discoveryWarning || r.note}
        </article>
      ))}
      {!data.items.length && <p>Загрузок ещё нет.</p>}
      <Pager {...data} />
    </>
  )
}

export function ImportCard() {
  const { id } = useParams()
  const { data: r, error } = useJournal<Detail>(
    '/imports/' + id,
    (x) => x.status === 'running' || x.receipts.some((d) => ['pending', 'retry'].includes(d.status)),
  )
  if (!r) return <State error={error} />
  return (
    <>
      <Back fallback="/imports" />
      <Title>Запуск № {r.id}</Title>
      <p>
        {labels[r.status]} · {date(r.started)} · Обработано {r.documents.length} · Страниц {r.pages}
      </p>
      <p>
        {r.note} {r.discoveryWarning}
      </p>
      {r.registry?.map((g) => (
        <article className="panel" key={g.planYear + '-' + g.pass}>
          <h2>{g.planYear} · {g.pass === 1 ? 'Поиск планов' : 'Повторная сверка'}</h2>
          <p>Страниц {g.pages} · Уникальных планов {g.found} · ЕИС{' '}
            {g.expected ?? (g.minimum ? 'не менее ' + g.minimum : 'нет точного числа')}
          </p>
          {g.pass === 1 && <p>Обработано документов за год · {g.processed}</p>}
          {g.warning && <p>{g.warning}</p>}
        </article>
      ))}
      {r.scopes.map((s) => (
        <article className="panel" key={s.planYear}>
          <h2>
            {s.planYear} · {s.reason}
          </h2>
          <p>
            Найдено {s.found} из {s.expected ?? 'неизвестного числа'} · Проверено {s.processed} · Пропущено{' '}
            {s.skipped} · Ожидают {s.pending} · На проверке {s.quarantined} · Ошибок {s.errors}
          </p>
        </article>
      ))}
      {r.documents.map((d) => (
        <div className="panel" key={d.id}>
          {d.planNumber} · Ред. {d.version} · {labels[d.outcome]} · {labels[d.provider] || 'ЕИС'}
          <small>{d.note}</small>
        </div>
      ))}
      {!!r.receipts.length && (
        <details className="panel">
          <summary>Квитанции · {r.receipts.length}</summary>
          {r.receipts.map((d) => (
            <div key={d.deliveryId} className="payment">
              <b>
                {labels[d.messageType] || 'Пакет'} · {labels[d.status]}
              </b>{' '}
              · {labels[d.provider]} · {date(d.received)}
              <p>
                {d.planNumber || d.planYear} · {labels[d.reason] || d.reason || 'Решение ожидается'}
              </p>
              <small>
                Доставка {d.deliveryId} · Попыток {d.attempts} · Ручных повторов {d.failures}
              </small>
            </div>
          ))}
        </details>
      )}
    </>
  )
}
