import { Link, useLocation } from 'react-router-dom'
import { useLayoutEffect, useState, type CSSProperties } from 'react'
import { date, money, type CatalogResult } from '../api/client'
import { Pager } from './Pager'
import { Icon } from './Icon'

// Закладка действует в текущей вкладке и только для исходного отбора.
const returns = new Map<string, { id: string; top: number }>()
let initial = true
export function CatalogResults({ result: r }: { result: CatalogResult }) {
  const url = useLocation()
  const state = { from: '/' + url.search }
  const reset = new URLSearchParams(url.search)
  reset.delete('page')
  const start = '/?' + reset
  const [first] = useState(initial)
  const [lost, setLost] = useState(false)
  function remember(id: string) {
    returns.clear()
    returns.set(url.search, { id, top: window.scrollY })
  }
  useLayoutEffect(() => {
    initial = false
    const last = returns.get(url.search)
    if (!last) return
    returns.delete(url.search)
    const row = document.getElementById('position-' + last.id)
    if (row) {
      window.scrollTo(0, last.top)
      row.focus({ preventScroll: true })
    } else {
      setLost(true)
      document.getElementById('main')?.focus()
    }
  }, [url.search])
  return (
    <>
      {lost && <p role="status">Позиция больше не входит в отбор.</p>}
      <section className="metrics" aria-label="Сводка по отбору">
        <div>
          Позиции<strong>{r.summary.positions.toLocaleString('ru')}</strong>
        </div>
        <div>
          Заказчики<strong>{r.summary.customers}</strong>
        </div>
        <div>
          Финансирование
          <strong>
            {r.summary.positions && r.summary.missing === r.summary.positions
              ? 'Не указано'
              : money(r.summary.total)}
          </strong>
          {!!r.summary.missing && <small>Без суммы · {r.summary.missing}</small>}
        </div>
        <div>
          По году позиции
          {r.years.map((y) => (
            <div key={y.plannedYear} className="bar">
              {y.plannedYear ?? '—'}
              <span>
                <i style={{ width: y.width + '%' }} />
              </span>
              <b>{y.quantity}</b>
            </div>
          ))}
        </div>
      </section>
      <p className="caption">
        Проверенных планов · {r.coverage.plans}　 Устаревших · {r.coverage.outdated}　 Загрузка ·{' '}
        {r.coverage.loaded || 'нет данных'}　
        <Link to="/imports">
          Проверить охват <Icon name="arrow" />
        </Link>
      </p>
      <div className="table">
        <div className="row head">
          <span>Предмет закупки</span>
          <span>Заказчик</span>
          <span>Год позиции</span>
          <span>Финансирование</span>
        </div>
        {r.items.map((p, index) => (
          <article
            className={first && index < 6 ? 'row appear' : 'row'}
            style={{ '--order': index } as CSSProperties}
            key={p.id}
          >
            <div>
              <Link
                className="strong"
                id={'position-' + p.id}
                onClick={() => remember(p.id)}
                to={'/positions/' + p.id}
                state={state}
              >
                {p.title || 'Без названия'}
              </Link>
              <small>
                <Icon name="group" /> План {p.planYear} · № {p.number} · Ред. {p.version} ·{' '}
                {date(p.published)}
              </small>
              <small>ОКПД2 · {String(p.codes || 'Не указано')}</small>
              {p.reasons && <small className="accent">{p.reasons}</small>}
            </div>
            <div>
              <Link onClick={() => remember(p.id)} to={'/customers/' + p.customerId} state={state}>
                <Icon name="customers" /> {p.customerName}
              </Link>
              <small>ИНН {p.inn || 'не указан'}</small>
            </div>
            <div>
              <span className="mobile">Год позиции · </span>
              {p.plannedYear ?? 'Не указано'}
            </div>
            <b>{money(p.amount)}</b>
          </article>
        ))}
        {!r.items.length && (
          <p className="panel">
            {r.page > 1 ? (
              <Link to={start}>К первой странице</Link>
            ) : r.coverage.plans || r.coverage.outdated ? (
              <>
                По этим условиям позиций нет. <Link to="/">Сбросить отбор</Link>
              </>
            ) : (
              <Link to="/imports">База пока пуста. Перейти к загрузкам</Link>
            )}
          </p>
        )}
      </div>
      <Pager {...r} />
    </>
  )
}
