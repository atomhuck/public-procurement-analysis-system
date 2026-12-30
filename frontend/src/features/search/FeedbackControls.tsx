import { useFeedback, type Choice, type Decision } from './useFeedback'

const labels: Record<Choice,string> = {
  suitable: 'Подходит', unsuitable: 'Не подходит', uncertain: 'Нужны сведения', clear: 'Сбросить оценку',
}

export function FeedbackControls(props: Decision) {
  const { current, saving, saved, choose, error, send, discard } = useFeedback(props)
  const choices: Choice[] = props.archived ? ['clear'] : ['suitable','unsuitable','uncertain','clear']
  return (
    <section className="feedback" aria-label="Решение специалиста">
      <h3>{props.archived ? 'Архивная редакция' : 'Моя оценка'}</h3>
      <div className="options">
        {choices.map(value =>
          <button key={value} type="button" aria-label={labels[value]} disabled={saving} aria-pressed={current.value === value && value !== 'clear'}
            onClick={() => choose(value)}>{labels[value]}</button>)}
        {!props.archived && <button type="button" aria-label="Приоритетная" disabled={saving} aria-pressed={current.priority}
          onClick={() => choose('suitable',!current.priority)}>
          <span aria-hidden="true">{current.priority ? '★' : '☆'}</span>Приоритетная
        </button>}
      </div>
      <p className="caption">Версия {current.revision} · {current.value === 'clear' ? 'Без оценки' : labels[current.value]}
        {current.priority && ' · Приоритет'}</p>
      {saving && <p role="status">Сохраняем…</p>}
      {saved && <p role="status">Решение сохранено</p>}
      {error && <div role="alert" className="notice">
        <p>{error.message}</p>
        <p>Ваш выбор · {error.intent.priority ? 'Приоритетная' : labels[error.intent.value]}</p>
        {error.current ? <div className="options">
          <button onClick={() => choose(error.intent.value,error.intent.priority)}>Применить мой выбор</button>
          <button onClick={discard}>Оставить сохранённое</button>
        </div> : (!error.status || error.status >= 500) &&
          <button onClick={() => send(error.intent)}>Повторить сохранение</button>}
      </div>}
    </section>
  )
}
