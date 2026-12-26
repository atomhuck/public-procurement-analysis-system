import { useState, type FormEvent } from 'react'
import { Link, useLocation, useSearchParams } from 'react-router-dom'
import { BellPlus, Search, SlidersHorizontal } from 'lucide-react'
import { State, Title, Pager } from '../App'
import { useApi, query, money, date, type CatalogResult, type Filters, type Profile } from '../api/client'

const extra = {
  customer: 'Название заказчика',
  inn: 'ИНН',
  okpdPrefix: 'ОКПД2',
  planYear: 'Год плана',
  minAmount: 'Сумма от, ₽',
  maxAmount: 'Сумма до, ₽',
  exclude: 'Исключить через ;',
  customerId: 'ID заказчика',
}

export function Profiles({ value }: { value?: string }) {
  const { data } = useApi<Profile[]>('/profiles')
  return (
    <label>
      Направление
      <select key={data?.length} name="profile" defaultValue={value}>
        <option value="">Все направления</option>
        {data?.map((p) => (
          <option key={p.id} value={p.id}>
            {p.name}
          </option>
        ))}
      </select>
    </label>
  )
}

/** Адрес — единственный источник применённых условий. Отправка формы возвращает первую страницу. */
export default function Catalog() {
  const url = useLocation()
  const [params, set] = useSearchParams()
  const f = Object.fromEntries(params)
  const [show, toggle] = useState(Object.keys(extra).some((k) => f[k]))
  const { data: r, error } = useApi<CatalogResult>('/catalog' + url.search)
  function apply(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    set(query(Object.fromEntries(new FormData(e.currentTarget)) as Filters))
  }
  const state = { from: '/' + url.search }
  return (
    <>
      <Title
        action={
          <Link className="primary" state={state} to={'/subscriptions?new=1&' + params}>
            <BellPlus size={17} />
            Создать подписку
          </Link>
        }
      >
        Каталог позиций
      </Title>
      <form className="panel" key={url.search} onSubmit={apply}>
        <div className="search">
          <label>
            Предмет закупки
            <input name="q" defaultValue={f.q} placeholder="Например, схема теплоснабжения" />
          </label>
          <Profiles value={f.profile} />
          <label>
            Год позиции
            <input name="year" inputMode="numeric" placeholder="Все годы" defaultValue={f.year} />
          </label>
          <button className="primary">
            <Search size={16} />
            Найти
          </button>
        </div>
        <div className="grid" hidden={!show}>
          {Object.entries(extra).map(([name, label]) => (
            <label key={name}>
              {label}
              <input name={name} defaultValue={f[name]} />
            </label>
          ))}
        </div>
        <div className="line options">
          <button type="button" className="link" aria-expanded={show} onClick={() => toggle(!show)}>
            <SlidersHorizontal size={15} />
            {show ? 'Скрыть фильтры' : 'Все фильтры'}
          </button>
          <Link to="/" onClick={() => toggle(false)}>
            Сбросить
          </Link>
          <select
            aria-label="Сортировка"
            name="sort"
            defaultValue={f.sort}
            onChange={(e) => e.target.form?.requestSubmit()}
          >
            <option value="dateDesc">Сначала свежие</option>
            <option value="dateAsc">Сначала ранние</option>
            <option value="amountDesc">Сначала дорогие</option>
            <option value="amountAsc">Сначала дешёвые</option>
          </select>
        </div>
      </form>
      {!r ? (
        <State error={error} />
      ) : (
        <>
          <section className="metrics" aria-label="Сводка по отбору">
            <div>
              Позиции<strong>{r.summary.positions.toLocaleString('ru')}</strong>
            </div>
            <div>
              Заказчики<strong>{r.summary.customers}</strong>
            </div>
            <div>
              Финансирование<strong>{money(r.summary.total)}</strong>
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
            {r.coverage.loaded || 'нет данных'}　<Link to="/imports">{r.coverage.lastRun || 'Журнал'}</Link>
          </p>
          <div className="table">
            <div className="row head">
              <span>Предмет закупки</span>
              <span>Заказчик</span>
              <span>Год</span>
              <span>Финансирование</span>
            </div>
            {r.items.map((p) => (
              <article className="row" key={p.id}>
                <div>
                  <Link className="strong" to={'/positions/' + p.id} state={state}>
                    {p.title || 'Без названия'}
                  </Link>
                  <small>
                    № {p.number} · Ред. {p.version} · {date(p.published)}
                  </small>
                  <small>ОКПД2 · {String(p.codes || 'Не указано')}</small>
                  {p.reasons && <small className="accent">{p.reasons}</small>}
                </div>
                <div>
                  <Link to={'/customers/' + p.customerId} state={state}>
                    {p.customerName}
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
                По этим условиям позиций нет. <Link to="/">Сбросить отбор</Link>
              </p>
            )}
          </div>
          <Pager {...r} />
        </>
      )}
    </>
  )
}
