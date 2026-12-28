import { Icon } from '../components/Icon'
import { Confirmation } from '../components/Confirmation'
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
  notifyDuringInitialLoad: boolean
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
function Editor({ rule, done, reload }: { rule?: Rule; done: (saved?: Rule) => void; reload: () => void }) {
  const [params] = useSearchParams()
  const c = rule?.conditions || Object.fromEntries(params)
  const transfer = !!(c.customer || c.inn)
  const [customer, select] = useState(transfer ? '' : c.customerId || '')
  const [omit, exclude] = useState(false)
  const [number, page] = useState(1)
  const { data: matches, error: lookup } = useApi<{
    items: { id: string; customerName: string; inn: string; kpp: string }[]
    hasNext: boolean
  }>(transfer && !omit ? '/customers?q=' + encodeURIComponent(c.inn || c.customer) + '&page=' + number : '')
  const unresolved = transfer && !omit && !customer
  // Это параметр доставки, поэтому он не попадает в conditions при чтении FormData.
  const [notifyDuringInitialLoad, setNotifyDuringInitialLoad] = useState(
    rule?.notifyDuringInitialLoad ?? false,
  )
  const [conflict, stale] = useState(false)
  const [preview, show] = useState<Preview>()
  const [message, set] = useState('')
  const [busy, wait] = useState(false)
  const attempt = useRef({ key: crypto.randomUUID(), body: '' })
  const verified = useRef('')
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
      notifyDuringInitialLoad,
      state: rule?.state || 'active',
    }
    const signature = JSON.stringify(body)
    if (busy || unresolved || conflict) return
    if (save && (!preview || signature !== verified.current)) {
      show(undefined)
      set('Повторите предпросмотр')
      return
    }
    if (attempt.current.body !== signature) attempt.current = { key: crypto.randomUUID(), body: signature }
    wait(true)
    set('')
    try {
      if (!save) {
        show(undefined)
        const result = await api<Preview>('/subscriptions/preview', 'POST', body)
        verified.current = signature
        show(result)
      } else {
        const saved = rule
          ? await api<Rule>('/subscriptions/' + rule.id, 'PUT', body, { 'If-Match': String(rule.revision) })
          : await api<Rule>('/subscriptions', 'POST', body, { 'Idempotency-Key': attempt.current.key })
        done(saved)
      }
    } catch (e) {
      if ((e as { status?: number }).status === 412) stale(true)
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
        verified.current = ''
      }}
      onSubmit={(e) => {
        e.preventDefault()
        submit(true)
      }}
    >
      <h2>{rule ? 'Изменить подписку' : 'Новая подписка'}</h2>
      <p>Выберите тему или конкретного заказчика. Все заполненные условия применяются вместе.</p>
      <fieldset disabled={busy}>
        <legend>Условия отбора</legend>
        {transfer && (
          <section>
            <p>
              Из каталога · Название {c.customer || '—'} · ИНН {c.inn || '—'}
            </p>
            <p>Сверьте реквизиты. Подписка отслеживает одну организацию по ID.</p>
            {!omit && (
              <>
                {lookup && <State error={lookup} />}
                <label>
                  Выберите организацию
                  <select value={customer} name="customerId" onChange={(e) => select(e.target.value)}>
                    <option value="">Не выбрана</option>
                    {matches?.items.map((m) => (
                      <option key={m.id} value={m.id}>
                        {m.customerName} · ИНН {m.inn || '—'} · КПП {m.kpp || '—'} · ID {m.id}
                      </option>
                    ))}
                  </select>
                </label>
                {matches && !matches.items.length && <p>По этим реквизитам организация не найдена.</p>}
                {(number > 1 || matches?.hasNext) &&
                  [number - 1, number + 1].map((n) => (
                    <button
                      type="button"
                      key={n}
                      disabled={n < 1 || (n > number && !matches?.hasNext)}
                      onClick={() => {
                        page(n)
                        select('')
                        show(undefined)
                      }}
                    >
                      {n < number ? 'Предыдущие' : 'Следующие'}
                    </button>
                  ))}
              </>
            )}
            <label className="check">
              <input
                type="checkbox"
                checked={omit}
                onChange={(e) => {
                  exclude(e.target.checked)
                  select('')
                }}
              />
              Исключить название и ИНН из условий
            </label>
          </section>
        )}
        <div className="grid">
          <label>
            Название подписки
            <input required maxLength={100} name="name" defaultValue={rule?.name} />
          </label>
          <Profiles value={c.profile} />
          {Object.entries(fields)
            .filter(([key]) => !transfer || key !== 'customerId')
            .map(([name, label]) => (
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
        <Link to="/customers" target="_blank" rel="noreferrer">
          Справочник заказчиков ↗
        </Link>
      </fieldset>
      <fieldset disabled={busy}>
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
        <div className="initialLoad">
          <label className="check">
            <input
              type="checkbox"
              role="switch"
              aria-describedby="initial-load-hint"
              checked={notifyDuringInitialLoad}
              onChange={(e) => setNotifyDuringInitialLoad(e.target.checked)}
            />
            Уведомлять при первичном сборе
          </label>
          <p id="initial-load-hint">
            {notifyDuringInitialLoad
              ? 'Учитываем выбранные события с момента сохранения. Чтобы получать сообщения о впервые найденных позициях, выберите «Впервые обнаружено».'
              : 'Уведомления начнут поступать после первого полного обхода за соответствующий год плана.'}
          </p>
        </div>
      </fieldset>
      <div className="actions">
        <button type="button" disabled={busy || unresolved || conflict} onClick={() => submit(false)}>
          Предпросмотр
        </button>
        <button className="primary" disabled={busy || !preview || unresolved || conflict}>
          Сохранить
        </button>
        <button type="button" disabled={busy} onClick={() => done()}>
          Закрыть
        </button>
      </div>
      {message && <p role="alert">{message}</p>}
      {conflict && (
        <button type="button" onClick={reload}>
          Загрузить актуальную версию
        </button>
      )}
      {busy && <p role="status">Ждём ответ…</p>}
      {preview && (
        <section aria-live="polite">
          <p>Предпросмотр. Правило ещё не сохранено.</p>
          <h3>Совпадений · {preview.count}</h3>
          <p>По уже загруженным позициям сообщения задним числом не придут.</p>
          {preview.building && <p>Первичный сбор ещё идёт.</p>}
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
  const [notice, confirmSave] = useState<{ text: string; id?: string }>()
  const [pending, lock] = useState(false)
  function done(saved?: Rule) {
    confirmSave(saved ? { text: rule ? 'Подписка изменена' : 'Подписка создана', id: saved.id } : undefined)
    setParams({})
    refresh((x) => x + 1)
    set('')
  }
  async function change(r: Rule, remove = false) {
    if (remove && !confirm('Удалить подписку «' + r.name + '»?')) return
    lock(true)
    confirmSave(undefined)
    try {
      const body = {
        name: r.name,
        conditions: r.conditions,
        eventTypes: r.eventTypes,
        notifyDuringInitialLoad: r.notifyDuringInitialLoad ?? false,
        state: r.state === 'active' ? 'paused' : 'active',
      }
      await api('/subscriptions/' + r.id, remove ? 'DELETE' : 'PUT', remove ? undefined : body, {
        'If-Match': String(r.revision),
      })
      done()
      confirmSave({
        text: remove
          ? 'Подписка удалена'
          : r.state === 'active'
            ? 'Подписка приостановлена'
            : 'Подписка возобновлена',
      })
    } catch (e) {
      set((e as Error).message)
    } finally {
      lock(false)
    }
  }
  return (
    <>
      {params.has('new') && <Back />}
      <Title
        action={
          <Link id="subscribe" to="?new=1">
            <span>
              <Icon name="subscribe" />
              Создать подписку
            </span>
          </Link>
        }
      >
        Подписки
      </Title>
      {message && <p role="alert">{message}</p>}
      {!params.has('new') && !params.has('edit') && (
        <Confirmation>
          {notice && (
            <>
              <span>{notice.text}</span>
              {notice.id && <a href={'#rule-' + notice.id}>К правилу</a>}
            </>
          )}
        </Confirmation>
      )}
      {(params.has('new') || rule) && (
        <Editor
          key={rule ? rule.id + '-' + rule.revision : params.toString()}
          rule={rule}
          done={done}
          reload={() => refresh((n) => n + 1)}
        />
      )}
      {!data ? (
        <State error={error} />
      ) : data.length ? (
        data.map((r) => (
          <article className="panel" key={r.id} id={'rule-' + r.id} tabIndex={-1}>
            <h2>{r.name}</h2>
            <p>
              {r.state === 'active' ? 'Активна' : 'На паузе'} · Версия {r.revision}
              {r.building && ' · Не все годы полностью проверены'}
            </p>
            <p>{r.eventTypes.map((k) => types[k]).join(' · ')}</p>
            <p>Уведомления при первичном сборе · {r.notifyDuringInitialLoad ? 'Включены' : 'Выключены'}</p>
            <div className="actions">
              <button onClick={() => setParams({ edit: r.id })}>Изменить</button>
              <button disabled={pending} onClick={() => change(r)}>
                {r.state === 'active' ? 'Приостановить' : 'Возобновить'}
              </button>
              <button disabled={pending} onClick={() => change(r, true)}>
                Удалить
              </button>
            </div>
          </article>
        ))
      ) : (
        <p>Подписок пока нет.</p>
      )}
    </>
  )
}
