import { Link } from 'react-router-dom'
import { date, useApi } from '../../api/client'

export type Coverage = { eligible: number; indexed: number; pending: number; failed: number }
type Status = Coverage & {
  state: string
  years: { planYear: number; state: string }[]
  copyUpdatedAt: string | null
}
const labels: Record<string, string> = {
  building: 'Идёт индексация', disabled: 'Поиск выключен', unavailable: 'Модель недоступна',
  ready: 'Индекс готов', partial: 'Индекс неполный',
}

export function SearchStatus() {
  const { data, error } = useApi<Status>('/search/status')
  if (error) return <p>Не удалось проверить индекс. <button onClick={error.retry}>Проверить ещё раз</button></p>
  if (!data) return <p role="status">Проверяем индекс…</p>
  return (
    <section className="caption" aria-label="Состояние индекса">
      <strong>{labels[data.state]} · {data.indexed} из {data.eligible}</strong>
      {' · '}В очереди {data.pending} · Ошибок {data.failed}
      <div>Последнее обновление копии · {data.copyUpdatedAt ? date(data.copyUpdatedAt) : 'неизвестно'}</div>
      {data.years.map(y => <span key={y.planYear}>{y.planYear} · {y.state === 'ready' ? 'сбор завершён' : 'сбор неполный'}　</span>)}
      <div><Link to="/imports">Проверить загрузки</Link> · <Link to="/quarantine">Карантин</Link></div>
    </section>
  )
}
