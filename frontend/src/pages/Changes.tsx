import { Link, useParams, useSearchParams } from 'react-router-dom'
import { date, query, useApi, type Page, type Position, type Filters } from '../api/client'
import { Back, Title, State, Pager } from '../App'
import { Facts } from './Position'

export const types: Filters = {
  ADDED: 'Добавление',
  FIRST_SEEN: 'Впервые обнаружено',
  CHANGED: 'Изменение',
  CANCELLED: 'Явная отмена',
  MISSING: 'Строка не найдена',
  REVIEW: 'Требуется проверка',
  RETURNED: 'Возвращение',
}
type Change = {
  id: string
  type: string
  title: string
  basis: string
  version: number
  gap: boolean
  previousVersion: number
  detected: string
  customerName: string
  before?: Position
  after?: Position
  changes: Record<string, unknown>
}

export default function Changes() {
  const [params, set] = useSearchParams()
  const { data, error } = useApi<Page<Change>>('/changes?' + params)
  return (
    <>
      <Title>Изменения</Title>
      <form
        className="panel grid"
        onSubmit={(e) => {
          e.preventDefault()
          set(query(Object.fromEntries(new FormData(e.currentTarget)) as Filters))
        }}
      >
        <label>
          Событие
          <select name="type" defaultValue={params.get('type') || ''}>
            <option value="">Все виды</option>
            {Object.entries(types).map(([k, v]) => (
              <option value={k} key={k}>
                {v}
              </option>
            ))}
          </select>
        </label>
        {Object.entries({
          planNumber: 'Номер плана',
          customerId: 'ID заказчика',
          trackId: 'ID истории',
          from: 'С даты',
          to: 'По дату',
        }).map(([k, v]) => (
          <label key={k}>
            {v}
            <input
              type={['from', 'to'].includes(k) ? 'date' : 'text'}
              name={k}
              defaultValue={params.get(k) || ''}
            />
          </label>
        ))}
        <button className="primary">Показать</button>
      </form>
      {!data ? (
        <State error={error} />
      ) : (
        <>
          {data.items.map((e) => (
            <article className="panel" key={e.id}>
              <small>
                {date(e.detected)} · {types[e.type]} · Ред. {e.version}
              </small>
              <Link to={'/changes/' + e.id} state={{ from: '/changes?' + params }}>
                {e.title}
              </Link>
              <small>{e.customerName}</small>
            </article>
          ))}
          {!data.items.length && <p>Изменений по этим условиям пока нет.</p>}
          <Pager {...data} />
        </>
      )}
    </>
  )
}

/** Пропуск между наблюдениями не заполняется предполагаемыми редакциями. */
export function ChangeCard() {
  const { id } = useParams()
  const { data: e, error } = useApi<Change>('/changes/' + id)
  if (!e) return <State error={error} />
  return (
    <>
      <Back fallback="/changes" />
      <Title>{types[e.type]}</Title>
      <p>
        {date(e.detected)} · Редакция {e.version} · Основание сравнения — {e.basis || types[e.type]}
        {e.gap && ' · Промежуточные версии недоступны'}
      </p>
      {e.type === 'MISSING' && <p>Исчезновение строки не подтверждает отмену.</p>}
      {e.type === 'FIRST_SEEN' && <p>Давность появления позиции неизвестна.</p>}
      <div className="pair">
        {(
          [
            ['Было', e.before],
            ['Стало', e.after],
          ] as const
        ).map(([title, p]) => (
          <section key={title}>
            <h2>{title}</h2>
            {p ? (
              <>
                <Link state={{ from: '/changes/' + id }} to={'/positions/' + p.id}>
                  Открыть редакцию {p.version}
                </Link>
                <Facts p={p} />
              </>
            ) : (
              <p>Строка отсутствует</p>
            )}
          </section>
        ))}
      </div>
    </>
  )
}
