import { Confirmation } from '../components/Confirmation'
import { useState, useEffect } from 'react'
import { Link, useParams, useSearchParams } from 'react-router-dom'
import { api, useApi, date, money, type Page } from '../api/client'
import { Title, Back, State, Pager } from '../App'
import { types } from './Changes'
import { inboxRefreshMs, previewAutoRefresh, useAutoRead } from '../api/useJournal'

type Message = {
  id: string
  readAt: string | null
  detected: string
  type: string
  title: string
  customerName: string
  positionId: string
  eventId: string
  amount: string
  plannedYear: number
  published: string
  preview: string
  maxStatus: string | null
  reasons: { subscriptionId: string; name: string; revision: number; side: string }[]
}

// Макет и локальное прочтение доступны независимо от результата последней попытки.
function MaxStatus({ status }: { status: Message['maxStatus'] }) {
  const labels: Record<string, string> = {
    disabled: 'Отправка выключена',
    simulated: 'Пробный запуск без отправки',
    failed: 'Ошибка отправки. Сообщение сохранено во входящих',
    uncertain: 'Доставка не подтверждена. Автоматического повтора не будет',
  }
  return <p>MAX · {labels[status ?? ''] ?? 'Нет данных о доставке'}</p>
}

export default function Notifications() {
  const [params, set] = useSearchParams()
  const path = '/notifications?' + params
  const { data, error } = useAutoRead<Page<Message> & { unread: number }>(
    path,
    () => previewAutoRefresh,
    inboxRefreshMs,
  )
  // Новые сообщения могут вытеснить последнюю ссылку со страницы. До потери фокуса
  // оставляем её на месте, но сразу обновляем счётчик и остальные видимые сообщения.
  const [focused, hold] = useState<{ path: string; message: Message }>()
  const items = data?.items ?? []
  const retained = focused?.path === path && !items.some((n) => n.id === focused.message.id)
  const visible = retained ? [...items, focused.message] : items
  useEffect(() => {
    if (data) window.dispatchEvent(new CustomEvent('inbox-count', { detail: data.unread }))
  }, [data])
  return (
    <>
      <Title>Входящие</Title>
      <div className="actions">
        <button onClick={() => set({})}>Все</button>
        <button onClick={() => set({ unreadOnly: 'true' })}>Непрочитанные · {data?.unread ?? '—'}</button>
      </div>
      {data && error && <State error={error} />}
      {!data ? (
        <State error={error} />
      ) : (
        <>
          {visible.map((n) => (
            <article className="panel" key={n.id}>
              <small>
                {!n.readAt && '● Новое · '}
                {types[n.type]} · {date(n.detected)}
              </small>
              <Link
                to={'/notifications/' + n.id}
                onFocus={() => previewAutoRefresh && hold({ path, message: n })}
                onBlur={() => hold(undefined)}
                state={{ from: '/notifications?' + params }}
              >
                {n.title}
              </Link>
              <p>
                {n.customerName} · {money(n.amount)}
              </p>
              <MaxStatus status={n.maxStatus} />
              <small>{n.reasons.map((r) => r.name).join(' · ')}</small>
            </article>
          ))}
          {!visible.length && <p>Сообщений пока нет.</p>}
          <Pager {...data} />
        </>
      )}
    </>
  )
}

/** Открытие не меняет отметку прочтения. Обновляем счётчик только после ответа. */
export function MessageCard() {
  const { id } = useParams()
  const [changed, update] = useState<Message>()
  const [busy, wait] = useState(false)
  const [message, set] = useState('')
  const { data, error } = useApi<Message>('/notifications/' + id)
  const n = changed?.id === id ? changed : data
  if (!n) return <State error={error} />
  return (
    <>
      <Back fallback="/notifications" />
      <Title>{types[n.type]}</Title>
      <article className="panel">
        <h2>{n.title}</h2>
        <p>{n.customerName}</p>
        <p>
          Год позиции · {n.plannedYear ?? '—'}　 Финансирование · {money(n.amount)}
        </p>
        <p>
          Обнаружено · {date(n.detected)}　 Опубликовано · {date(n.published)}
        </p>
        <h3>Причины отбора</h3>
        {n.reasons.map((r) => (
          <p key={r.subscriptionId}>
            {r.name} · Версия {r.revision} · {r.side}
          </p>
        ))}
        <div className="actions">
          <Link state={{ from: '/notifications/' + id }} to={'/positions/' + n.positionId}>
            Открыть позицию
          </Link>
          <Link state={{ from: '/notifications/' + id }} to={'/changes/' + n.eventId}>
            Посмотреть событие
          </Link>
          <button
            aria-disabled={busy}
            onClick={() => {
              if (busy) return
              wait(true)
              set('')
              api<Message>('/notifications/' + id + '/read', 'PUT', { read: !n.readAt })
                .then((response) => {
                  update(response)
                  window.dispatchEvent(new Event('read'))
                })
                .catch((e) => set(e.message))
                .finally(() => wait(false))
            }}
          >
            {n.readAt ? 'Отметить непрочитанным' : 'Отметить прочитанным'}
          </button>
        </div>
        <Confirmation key={String(n.readAt)}>
          {changed?.id === id && (n.readAt ? 'Сообщение прочитано' : 'Сообщение отмечено непрочитанным')}
        </Confirmation>
        {message && <p role="alert">{message}</p>}
      </article>
      <div className="panel">
        <h2>Макет MAX</h2>
        <MaxStatus status={n.maxStatus} />
        <pre>{n.preview}</pre>
      </div>
    </>
  )
}
