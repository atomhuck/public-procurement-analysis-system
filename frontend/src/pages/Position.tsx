import { useState } from 'react'
import { Link, useLocation, useParams } from 'react-router-dom'
import { api, useApi, date, money, type Position as Row } from '../api/client'
import { Icon } from '../components/Icon'
import { Back, Title, State } from '../App'

/** Точный адрес редакции сохраняется даже у отсутствующей или отменённой строки. */
export function Facts({ p }: { p: Row }) {
  return (
    <article className="panel facts">
      <h2>{p.title}</h2>
      <p>
        <small>Заказчик</small>
        <Icon name="customers" /> <Link to={'/customers/' + p.customerId}>{p.customerName}</Link>
      </p>
      <p>
        План {p.planNumber} · Ред. {p.version} · Строка {p.number} · {date(p.published)}
      </p>
      <p>ИКЗ {p.ikz}</p>
      <dl className="years">
        <div>
          <dt>Год плана</dt>
          <dd>{p.planYear}</dd>
        </div>
        <div>
          <dt>Год позиции</dt>
          <dd>{p.plannedYear ?? 'Не указано'}</dd>
        </div>
      </dl>
      <p>
        {p.cancelled === null ? 'Статус отмены неизвестен' : p.cancelled ? 'Отменена' : 'Не отменена'}
        {p.stale ? ' · План устарел' : p.version !== p.currentVersion ? ' · Историческая редакция' : ''}
      </p>
      <p>
        {p.basis} · ОКПД2{' '}
        {Object.entries(p.codes)
          .map(([k, v]) => [k, v].join(' '))
          .join(', ') || 'Не указано'}
      </p>
      {p.reasons && <p className="accent">{p.reasons}</p>}
      <div className="funds">
        <small>Финансирование</small>
        <strong>{money(p.amount)}</strong>
      </div>
      {Object.entries(p.payments || {}).map(([period, amount]) => (
        <div className="line payment" key={period}>
          {period === 'later' ? 'Далее' : period}
          <b>{money(amount)}</b>
        </div>
      ))}
      <div className="actions">
        <a href={p.cardUrl} rel="noreferrer" target="_blank">
          Карточка ЕИС ↗
        </a>
        {p.printUrl && (
          <a href={p.printUrl} rel="noreferrer" target="_blank">
            Печатная форма ↗
          </a>
        )}
      </div>
    </article>
  )
}

type Track = { positions: Row[]; events: { id: string; version: number; type: string; gap: boolean }[] }
function History({ id }: { id: string }) {
  const { data, error } = useApi<Track>('/tracks/' + id)
  if (!data) return <State error={error} />
  return (
    <div className="panel">
      <h2>История позиции</h2>
      {data.positions.map((p) => (
        <p key={p.id}>
          <Link to={'/positions/' + p.id}>Редакция {p.version}</Link> · {money(p.amount)}
        </p>
      ))}
      {data.events.map((e) => (
        <p key={e.id}>
          <Link to={'/changes/' + e.id}>Изменения в редакции {e.version}</Link>
          {e.gap && ' · Пропуск версий'}
        </p>
      ))}
    </div>
  )
}

export default function Position() {
  const { id } = useParams()
  const url = useLocation()
  const [rev, update] = useState(0)
  const [message, set] = useState('')
  const { data: p, error } = useApi<Row>('/positions/' + id, rev)
  if (!p) return <State error={error} />
  async function toggle(row: Row) {
    try {
      await api('/favorites/' + row.trackId, row.favorite ? 'DELETE' : 'PUT', { positionId: row.id })
      update((x) => x + 1)
      set('')
    } catch (e) {
      set(String(e))
    }
  }
  return (
    <>
      <Back />
      <Title
        action={
          p.trackState === 'confirmed' ? (
            <button className="primary" onClick={() => toggle(p)}>
              {p.favorite ? 'Убрать из избранного' : 'В избранное'}
            </button>
          ) : (
            <b>Связь требует проверки</b>
          )
        }
      >
        Позиция № {p.number}
      </Title>
      {message && <p role="alert">{message}</p>}
      <Facts p={p} />
      {p.trackId && <History key={url.pathname} id={p.trackId} />}
    </>
  )
}
