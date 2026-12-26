import { useState, useEffect, useRef } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { date, useApi, type Page } from '../api/client'
import { labels, type DocumentRow, type Receipt } from '../api/imports'
import { State, Pager } from '../App'

/** Адрес сохраняет выбранную страницу даже при обновлении сводки. */
export function ImportDetails({ id }: { id: string }) {
  const [params] = useSearchParams()
  const tab = params.get('tab')
  const [epoch, update] = useState(0)
  const path =
    tab === 'documents' || tab === 'receipts'
      ? '/imports/' + id + '/' + tab + '?page=' + encodeURIComponent(params.get('page') || '1')
      : ''
  const { data, error, received, loading } = useApi<Page<Receipt | DocumentRow>>(path, epoch, true)
  const heading = useRef<HTMLHeadingElement>(null)
  const previous = useRef(path)
  useEffect(() => {
    if (previous.current !== path) {
      heading.current?.focus()
      previous.current = path
    }
  }, [path])
  return (
    <section aria-label="Детализация">
      <div className="line">
        {[
          ['', 'Сводка'],
          ['documents', 'Документы'],
          ['receipts', 'Квитанции'],
        ].map(([key, title]) => (
          <Link
            key={key}
            aria-current={(tab || '') === key ? 'page' : undefined}
            to={key ? '?tab=' + key + '&page=1' : '/imports/' + id}
          >
            {title}
          </Link>
        ))}
      </div>
      {path && (
        <>
          <h2 tabIndex={-1} ref={heading}>
            {tab === 'documents' ? 'Документы запуска' : 'Квитанции запуска'}
          </h2>
          <div className="line">
            <small>
              {received &&
                'Список на ' +
                  new Date(received).toLocaleTimeString('ru-RU', { timeZone: 'Europe/Moscow' }) +
                  ' · Москва'}
            </small>
            <button aria-disabled={!!loading} onClick={() => !loading && update((n) => n + 1)}>
              Обновить список
            </button>
          </div>
          {(!data || error) && <State error={error} />}
          {data && (
            <div aria-busy={!!loading}>
              {data.items.map((d) =>
                'deliveryId' in d ? (
                  <div key={d.deliveryId} data-entry="" className="panel">
                    <b>
                      {labels[d.messageType] || 'Пакет'} · {labels[d.status] || d.status}
                    </b>{' '}
                    · {labels[d.provider]} · {date(d.received)}
                    <p>
                      {d.planNumber || d.planYear} ·{' '}
                      {d.reason ? labels[d.reason] || d.reason : 'Решение ожидается'}
                    </p>
                    <small>
                      Доставка {d.deliveryId} · Попыток {d.attempts} · Ручных повторов {d.failures}
                    </small>
                  </div>
                ) : (
                  <div key={d.id} data-entry="" className="panel">
                    {d.planNumber} · Ред. {d.version} · {labels[d.outcome] || d.outcome} ·{' '}
                    {labels[d.provider] || 'ЕИС'}
                    <small>{d.note}</small>
                  </div>
                ),
              )}
              {!data.items.length && <p>На этой странице записей нет.</p>}
              <Pager {...data} />
            </div>
          )}
        </>
      )}
    </section>
  )
}
