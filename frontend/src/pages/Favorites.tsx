import { Confirmation } from '../components/Confirmation'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Title, State } from '../App'
import { api, useApi, money } from '../api/client'

type Favorite = {
  trackId: string
  positionId: string
  originalPositionId: string
  title: string
  originalTitle: string
  originalAmount: string
  amount: string
  state: string
  currentVersion: number
  version: number
  cancelled: boolean
  stale: boolean
}

/** Спорная связь оставляет только безопасный переход к исходной строке. */
export default function Favorites() {
  const [rev, refresh] = useState(0)
  const [message, set] = useState('')
  const [removed, confirm] = useState(false)
  const [busy, wait] = useState(false)
  const { data, error, loading } = useApi<Favorite[]>('/favorites', rev, true)
  return (
    <>
      <Title>Избранное</Title>
      {message && <p role="alert">{message}</p>}
      <Confirmation>{removed && 'Позиция удалена из избранного'}</Confirmation>
      {data && error && <State error={error} />}
      {!data ? (
        <State error={error} />
      ) : data.length ? (
        data.map((f) => (
          <article className="panel" key={f.trackId}>
            <h2>{f.title || f.originalTitle}</h2>
            <p>
              <Link state={{ from: '/favorites' }} to={'/positions/' + f.originalPositionId}>
                При сохранении
              </Link>{' '}
              · {money(f.originalAmount)}
            </p>
            {f.state === 'review' ? (
              <strong>Требуется проверка связи</strong>
            ) : (
              <p>
                <Link state={{ from: '/favorites' }} to={'/positions/' + f.positionId}>
                  Последняя известная позиция
                </Link>{' '}
                · {money(f.amount)}
                {f.stale
                  ? ' · План устарел'
                  : f.currentVersion !== f.version
                    ? ' · Отсутствует в текущей редакции'
                    : f.cancelled
                      ? ' · Отменена'
                      : ''}
              </p>
            )}
            <button
              disabled={busy || loading}
              onClick={() => {
                wait(true)
                confirm(false)
                set('')
                api('/favorites/' + f.trackId, 'DELETE')
                  .then(() => {
                    confirm(true)
                    refresh((x) => x + 1)
                    document.querySelector<HTMLElement>('#main')?.focus()
                  })
                  .catch((e) => set(e.message))
                  .finally(() => wait(false))
              }}
            >
              Убрать из избранного
            </button>
          </article>
        ))
      ) : (
        <p>Откройте позицию в каталоге и добавьте её в избранное.</p>
      )}
    </>
  )
}
