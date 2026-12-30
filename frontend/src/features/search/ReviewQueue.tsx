import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, type Filters, type Page, type Position } from '../../api/client'
import { FeedbackControls } from './FeedbackControls'
import type { Feedback } from './useFeedback'

export type ReviewQuery = { query: string; profile?: string; filters: Filters }
type Entry = { position: Position; archived: boolean; contextToken: string; feedback: Feedback }

export function ReviewQueue({ request, close }: { request: ReviewQuery; close: () => void }) {
  const [state, filter] = useState('all')
  const [page, go] = useState(1)
  const [rows, show] = useState<Page<Entry>>()
  const [error, fail] = useState('')
  const [refresh, reload] = useState(0)

  useEffect(() => {
    const job = new AbortController()
    show(undefined)
    fail('')
    api<Page<Entry>>('/search/reviews','POST',{ ...request, state, page },{},job.signal)
      .then(data => { if (!job.signal.aborted) show(data) })
      .catch(e => { if (!job.signal.aborted) fail(e.message) })
    return () => job.abort()
  }, [request, state, page, refresh])

  return <section className="panel">
    <h2>Мои оценки · «{request.query}»</h2>
    <div className="options">
      <label>Статус решения
        <select value={state} onChange={e => { filter(e.target.value); go(1) }}>
          <option value="all">Все позиции</option>
          <option value="rated">Оценённые</option>
          <option value="priority">Приоритетные</option>
          <option value="uncertain">Нужны сведения</option>
          <option value="unseen">Без оценки</option>
        </select>
      </label>
      <button onClick={() => reload(n => n+1)}>Обновить список</button>
      <button onClick={close}>К результатам поиска</button>
    </div>
    <p className="caption">Включены решения по прежним редакциям. Состав списка обновляется по запросу.</p>
    {error ? <p role="alert">{error}</p> : !rows ? <p role="status">Загружаем решения…</p> : <>
      {!rows.items.length && <p>Позиции с таким статусом не найдены.</p>}
      {rows.items.map(({ position: p, archived, contextToken, feedback }) =>
        <article className="hit" key={contextToken}>
          <Link to={'/positions/' + p.id}>{p.title}</Link>
          <p>План {p.planNumber} · Ред. {p.version} · ИКЗ {p.ikz}</p>
          <FeedbackControls token={contextToken} id={p.id} feedback={feedback} archived={archived}
            change={next => show({ ...rows, items: rows.items.map(item => item.contextToken === contextToken ?
              { ...item, feedback: next } : item) })} />
        </article>)}
      <nav className="pager">
        {page>1 && <button onClick={() => go(page-1)}>Предыдущие решения</button>}
        Страница {page}
        {rows.hasNext && <button onClick={() => go(page+1)}>Следующие решения</button>}
      </nav>
    </>}
  </section>
}
