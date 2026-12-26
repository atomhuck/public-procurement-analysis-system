import { useState, useRef } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { Title, State, Back } from '../App'
import { api, useApi, money, type Filters, type Position } from '../api/client'
import { Profiles } from '../components/CatalogFilters'
import { types } from './Changes'

type Rule = {
  id: string
  name: string
  revision: number
  state: string
  conditions: Filters
  eventTypes: string[]
  building: boolean
}
type Preview = { count: number; items: Position[]; building: boolean }
const fields = {
  customerId: 'ID заказчика',
  q: 'Слова в предмете',
  exclude: 'Исключить через ;',
  okpdPrefix: 'ОКПД2',
  year: 'Год позиции',
  planYear: 'Год плана',
  minAmount: 'Сумма от, ₽',
  maxAmount: 'Сумма до, ₽',
}

function CustomerName({ id }: { id: string }) {
  const { data, error } = useApi<{ customerName: string; inn: string; kpp: string }>('/customers/' + id)
  return data ? (
    <p>
      {data.customerName} · ИНН {data.inn || '—'} · КПП {data.kpp || '—'}
    </p>
  ) : (
    <State error={error} />
  )
}

/** Ключ повторного создания обновляется при изменении формы, а не при сетевом сбое. */
function Editor({ rule, done }: { rule?: Rule; done: () => void }) {
  const [params] = useSearchParams()
  const c = rule?.conditions || Object.fromEntries(params)
  const [customer, select] = useState(c.customerId || '')
  const [preview, show] = useState<Preview>()
  const [message, set] = useState('')
  const [busy, wait] = useState(false)
  const key = useRef(crypto.randomUUID())
  const form = useRef<HTMLFormElement>(null)
  async function submit(save: boolean) {
    const data = new FormData(form.current!)
    const conditions = Object.fromEntries(
      [...data].filter(([k, v]) => !['name', 'events'].includes(k) && String(v).trim()),
    )
    const body = {
      name: data.get('name'),
      conditions,
      eventTypes: data.getAll('events'),
      state: rule?.state || 'active',
    }
    wait(true)
    set('')
    try {
      if (!save) show(await api<Preview>('/subscriptions/preview', 'POST', body))
      else {
        if (rule) await api('/subscriptions/' + rule.id, 'PUT', body, { 'If-Match': String(rule.revision) })
        else await api('/subscriptions', 'POST', body, { 'Idempotency-Key': key.current })
        done()
      }
    } catch (e) {
      set((e as Error).message)
    } finally {
      wait(false)
    }
  }
  return (
    <form
      ref={form}
      className="panel"
      onChange={() => {
        show(undefined)
        key.current = crypto.randomUUID()
      }}
      onSubmit={(e) => {
        e.preventDefault()
        submit(true)
      }}
    >
      <h2>{rule ? 'Изменить подписку' : 'Новая подписка'}</h2>
      <p>Выберите тему или конкретного заказчика. Все заполненные условия применяются вместе.</p>
      <p>При первом полном обходе каждого года архивные сообщения не создаются.</p>
      {(c.inn || c.customer) && (
        <p role="alert">
          Для наблюдения по названию или ИНН сначала выберите организацию в разделе «Заказчики».
        </p>
      )}
      <div className="grid">
        <label>
          Название подписки
          <input required maxLength={100} name="name" defaultValue={rule?.name} />
        </label>
        <Profiles value={c.profile} />
        {Object.entries(fields).map(([name, label]) => (
          <label key={name}>
            {label}
            <input
              name={name}
              defaultValue={c[name]}
              onChange={name === 'customerId' ? (e) => select(e.target.value) : undefined}
            />
          </label>
        ))}
      </div>
      {customer && <CustomerName id={customer} />}
      <Link to="/customers">Найти заказчика</Link>
      <fieldset>
        <legend>Уведомлять о событиях</legend>
        {['ADDED', 'FIRST_SEEN', 'CHANGED', 'CANCELLED'].map((k) => (
          <label className="check" key={k}>
            <input
              type="checkbox"
              name="events"
              value={k}
              defaultChecked={(rule?.eventTypes || ['ADDED', 'FIRST_SEEN']).includes(k)}
            />
            {k === 'CHANGED' ? 'Изменения и возврат' : types[k]}
          </label>
        ))}
      </fieldset>
      <div className="actions">
        <button type="button" disabled={busy} onClick={() => submit(false)}>
          Предпросмотр
        </button>
        <button className="primary" disabled={busy}>
          Сохранить
        </button>
        <button type="button" onClick={done}>
          Закрыть
        </button>
      </div>
      {message && <p role="alert">{message}</p>}
      {preview && (
        <section aria-live="polite">
          <h3>Совпадений · {preview.count}</h3>
          {preview.building && <p>Первичное наполнение ещё идёт.</p>}
          {preview.items.map((p) => (
            <p key={p.id}>
              {p.title} · {money(p.amount)}
            </p>
          ))}
        </section>
      )}
    </form>
  )
}

export default function Subscriptions() {
  const [params, setParams] = useSearchParams()
  const [revision, refresh] = useState(0)
  const [message, set] = useState('')
  const { data, error } = useApi<Rule[]>('/subscriptions', revision)
  const rule = data?.find((r) => r.id === params.get('edit'))
  function done() {
    setParams({})
    refresh((x) => x + 1)
    set('')
  }
  async function change(r: Rule, remove = false) {
    if (remove && !confirm('Удалить подписку «' + r.name + '»?')) return
    try {
      const body = {
        name: r.name,
        conditions: r.conditions,
        eventTypes: r.eventTypes,
        state: r.state === 'active' ? 'paused' : 'active',
      }
      await api('/subscriptions/' + r.id, remove ? 'DELETE' : 'PUT', remove ? undefined : body, {
        'If-Match': String(r.revision),
      })
      done()
    } catch (e) {
      set((e as Error).message)
    }
  }
  return (
    <>
      {params.has('new') && <Back />}
      <Title
        action={
          <Link className="primary" to="?new=1">
            Создать подписку
          </Link>
        }
      >
        Подписки
      </Title>
      {message && <p role="alert">{message}</p>}
      {(params.has('new') || rule) && <Editor key={rule?.id || 'new'} rule={rule} done={done} />}
      {!data ? (
        <State error={error} />
      ) : data.length ? (
        data.map((r) => (
          <article className="panel" key={r.id}>
            <h2>{r.name}</h2>
            <p>
              {r.state === 'active' ? 'Активна' : 'На паузе'} · Версия {r.revision}
              {r.building && ' · Не все годы полностью проверены'}
            </p>
            <p>{r.eventTypes.map((k) => types[k]).join(' · ')}</p>
            <div className="actions">
              <button onClick={() => setParams({ edit: r.id })}>Изменить</button>
              <button onClick={() => change(r)}>
                {r.state === 'active' ? 'Приостановить' : 'Возобновить'}
              </button>
              <button onClick={() => change(r, true)}>Удалить</button>
            </div>
          </article>
        ))
      ) : (
        <p>Подписок пока нет.</p>
      )}
    </>
  )
}
