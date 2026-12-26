import { Link, useParams, useSearchParams } from 'react-router-dom'
import { useApi, date, type Page } from '../api/client'
import { Back, Title, State, Pager } from '../App'

type Customer = {
  id: string
  customerName: string
  inn: string
  kpp: string
  plans: number
  documents: {
    planNumber: string
    planYear: number
    version: number
    stale: boolean
    cardUrl: string
    published: string
  }[]
}

export function Customers() {
  const [params, set] = useSearchParams()
  const { data, error } = useApi<Page<Customer>>('/customers?' + params)
  return (
    <>
      <Title>Заказчики</Title>
      <form
        className="panel line"
        onSubmit={(e) => {
          e.preventDefault()
          set({ q: String(new FormData(e.currentTarget).get('q')) })
        }}
      >
        <label>
          Название или полный ИНН
          <input name="q" defaultValue={params.get('q') || ''} />
        </label>
        <button className="primary">Найти</button>
      </form>
      {!data ? (
        <State error={error} />
      ) : (
        <>
          {data.items.map((c) => (
            <article key={c.id} className="panel">
              <Link to={'/customers/' + c.id} state={{ from: '/customers?' + params }}>
                {c.customerName}
              </Link>
              <small>
                ИНН {c.inn || '—'} · КПП {c.kpp || '—'} · Планов {c.plans}
              </small>
            </article>
          ))}
          {!data.items.length && <p>Заказчиков не найдено</p>}
          <Pager {...data} />
        </>
      )}
    </>
  )
}

/** Выбор выполняется по внутреннему id. Реквизиты нужны для сверки одноимённых организаций. */
export default function Customer() {
  const { id } = useParams()
  const { data: c, error } = useApi<Customer>('/customers/' + id)
  if (!c) return <State error={error} />
  return (
    <>
      <Back fallback="/customers" />
      <Title>Заказчик</Title>
      <article className="panel">
        <h2>{c.customerName}</h2>
        <p>
          ИНН {c.inn || '—'} · КПП {c.kpp || '—'} · Ростовская область
        </p>
        <div className="actions">
          <Link to={'/?customerId=' + id}>Позиции заказчика</Link>
          <Link
            state={{ from: '/customers/' + id }}
            className="primary"
            to={'/subscriptions?new=1&customerId=' + id}
          >
            Следить за заказчиком
          </Link>
        </div>
      </article>
      <h2>Планы-графики</h2>
      {!c.documents.length && <p>Актуальных планов пока нет.</p>}
      {c.documents.map((d) => (
        <div className="panel" key={d.planNumber}>
          <a target="_blank" rel="noreferrer" href={d.cardUrl}>
            {d.planNumber} ↗
          </a>{' '}
          · {d.planYear} год · Ред. {d.version} · {date(d.published)}
          {d.stale && <strong> Устарел</strong>}
        </div>
      ))}
    </>
  )
}
