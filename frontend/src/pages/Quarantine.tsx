import { useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { Title, Pager, State } from '../App'
import { api, date, type Page } from '../api/client'
import { useAutoRead } from '../api/useJournal'
import '../styles/quarantine.css'

const states = {
  resolved: 'Восстановлен',
  superseded: 'Есть новая редакция',
  pending: 'Ожидает разбора',
  processing: 'В обработке',
  waiting: 'Повтор запланирован',
  manual: 'Нужна проверка',
}
type Case = {
  id: string
  planNumber: string
  planYear: number | null
  version: number
  status: keyof typeof states
  reason: string | null
  detail: string | null
  strategy: string
  category: string | null
  failures: number
  attempts: number
  nextAt: string | null
  runId: string
  lastRun: number
  reviewed: boolean
  automatic: boolean
}
type Result = Page<Case> & {
  summary: { total: number; resolved: number; automatic: number; manual: number; open: number }
}

export default function Quarantine() {
  const [params, set] = useSearchParams()
  const [revision, refresh] = useState(0)
  const [busy, save] = useState('')
  const [message, report] = useState('')
  const { data, error, loading } = useAutoRead<Result>(
    '/quarantine?' + params + '&refresh=' + revision, () => true, 60000,
  )
  // Отметка чтения касается только последней ошибки редакции.
  async function review(item: Case) {
    save(item.id)
    try {
      await api('/quarantine/' + item.id + '/review', 'PUT', { reviewed: !item.reviewed })
      report(item.reviewed ? 'Отметка снята' : 'Проверка отмечена. Очередь обработки не изменилась.')
      refresh(v => v + 1)
    } catch {
      report('Не удалось сохранить отметку. Повторите попытку.')
    } finally {
      save('')
    }
  }
  if (!data) return <State error={error} />
  const stats = data.summary
  return (
    <div className="quarantine">
      <Title action={<button disabled={loading} onClick={() => refresh(v => v + 1)}>Обновить</button>}>
        Карантин
      </Title>
      <p>Одна строка на редакцию плана. Повторные ошибки собраны вместе.</p>
      <div className="q-metrics panel">
        <div>Всего редакций<strong>{stats.total}</strong></div>
        <div>Открыто<strong>{stats.open}</strong></div>
        <div>Нужна проверка<strong>{stats.manual}</strong></div>
        <div>Восстановлено<strong>{stats.resolved}</strong>автоповтором · {stats.automatic}</div>
      </div>
      <form className="q-filters" onSubmit={e => {
        e.preventDefault()
        const fields = new FormData(e.currentTarget)
        set({ number: String(fields.get('number')), filter: String(fields.get('filter')) })
      }}>
        <label>Номер плана
          <input key={params.get('number')} name="number" inputMode="numeric" pattern="[0-9]{0,18}"
            placeholder="Номер или его часть" defaultValue={params.get('number') || ''} />
        </label>
        <label>Показать
          <select name="filter" key={params.get('filter')} defaultValue={params.get('filter') || 'all'}>
            <option value="all">Все редакции</option>
            <option value="open">Открытые</option>
            <option value="manual">Нужна проверка</option>
            <option value="resolved">Восстановленные</option>
            <option value="unread">Без отметки</option>
          </select>
        </label>
        <button className="primary">Применить</button>
        <Link to="/quarantine" onClick={e => e.currentTarget.closest('form')?.reset()}>Сбросить</Link>
      </form>
      {error && <State error={error} />}
      <div role="status">{message}</div>
      {!data.items.length && <p className="panel">По этим условиям документов нет.</p>}
      {data.items.map(item => (
        <article className="panel q-case" key={item.id}>
          <div className="line">
            <h2>№ {item.planNumber}</h2>
            <span className={'q-state ' + item.status}>{states[item.status]}</span>
          </div>
          <div className="q-meta">План {item.planYear ?? '—'} · Редакция {item.version}
            {item.category && ' · ' + item.category}</div>
          <div className="q-body">
            <div><h3>Причина карантина</h3>{item.reason || 'См. журнал загрузки'}</div>
            <div><h3>Способ обработки</h3>{item.strategy}
              {item.detail && <div>{item.detail}</div>}
            </div>
            <div><h3>История</h3>Отклонений · {item.failures}<br />Повторов из ЕИС · {item.attempts} / 4
              {item.status === 'waiting' && <div>Не ранее {date(item.nextAt)} МСК, когда сборщик свободен</div>}
            </div>
          </div>
          <div className="line q-links">
            <Link to={'/imports/' + item.runId}>Ошибка · № {item.runId}</Link>
            {String(item.lastRun) !== item.runId &&
              <Link to={'/imports/' + item.lastRun}>Результат · № {item.lastRun}</Link>}
            <button type="button" disabled={!!busy || loading} aria-pressed={item.reviewed}
              onClick={() => review(item)}>
              {item.reviewed ? 'Проверено · снять отметку' : 'Отметить проверенным'}
            </button>
          </div>
        </article>
      ))}
      <Pager {...data} />
    </div>
  )
}
