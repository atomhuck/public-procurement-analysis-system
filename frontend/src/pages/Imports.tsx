import { Icon } from '../components/Icon'
import { Link, useParams, useSearchParams } from 'react-router-dom'
import { date } from '../api/client'
import { labels, type Journal, type Detail } from '../api/imports'
import { useJournal, active } from '../api/useJournal'
import { ImportDetails } from '../components/ImportDetails'
import { Title, Back, State, Pager } from '../App'

export default function Imports() {
  const [params] = useSearchParams()
  const { data, error } = useJournal<Journal>('/imports?' + params, (x) => x.items.some(active))
  if (!data) return <State error={error} />
  return (
    <>
      <Title action={<Link to="/quarantine">Карантин →</Link>}>Загрузки</Title>
      {error && <State error={error} />}
      {data.source.blocked && <p role="alert">Сбор остановлен. Нужна проверка оператора.</p>}
      <section className="grid">
        {data.coverage.map((c) => (
          <article key={c.planYear} className="panel">
            <h2>
              {c.planYear} · {c.state === 'ready' ? 'Наблюдение' : 'Наполнение'}
            </h2>
            <p>Полная проверка · {date(c.lastComplete)}</p>
            <p>Частичная · {date(c.lastPartial)}</p>
            <p>Загрузка формы · {date(c.lastLoaded)}</p>
          </article>
        ))}
      </section>
      <h2>Журнал</h2>
      {data.schedule.map((s) => (
        <p key={s.localDay}>
          Расписание · {s.localDay} · {labels[s.status]}
        </p>
      ))}
      {data.items.map((r) => (
        <article className="panel" key={r.id}>
          <Link state={{ from: '/imports?' + params }} to={'/imports/' + r.id}>
            Запуск № {r.id} · {labels[r.mode]} · {date(r.started)}
          </Link>
          <p>
            {labels[r.status]} · {r.years} · Страниц {r.pages} · Найдено {r.found} · Обработано {r.processed}{' '}
            из {r.expected ?? 'неизвестного числа'} · Ожидают {r.pending}
          </p>
          {r.discoveryWarning || r.note}
        </article>
      ))}
      {!data.items.length && <p>Загрузок ещё нет.</p>}
      <Pager {...data} />
    </>
  )
}

export function ImportCard() {
  const { id } = useParams()
  const { data: r, error } = useJournal<Detail>('/imports/' + id + '/summary', active)
  if (!r) return <State error={error} />
  return (
    <>
      <Back fallback="/imports" />
      <Title>Запуск № {r.id}</Title>
      <p>
        {labels[r.status]} · {date(r.started)} · Обработано {r.processed} · Ожидают {r.pending} · Страниц{' '}
        {r.pages}
      </p>
      <p>
        {r.note} {r.discoveryWarning}
      </p>
      <small>
        <Icon name="time" /> Сводка на {date(r.observedAt)} · Москва
      </small>
      {error && <State error={error} />}
      {r.source.blocked && <p role="alert">Сбор остановлен. Нужна проверка оператора.</p>}
      {!r.source.blocked &&
        !error &&
        r.status === 'running' &&
        r.estimates?.map((estimate) => (
          <section className="panel" key={estimate.planYear}>
            <h2>Печатные формы · {estimate.planYear}</h2>
            <p>
              Осталось запросить около {estimate.remaining.toLocaleString('ru-RU')} форм. При интервале{' '}
              {estimate.intervalSeconds} с это примерно {Math.floor(estimate.remainingSeconds / 3600)} ч{' '}
              {Math.floor(estimate.remainingSeconds / 60) % 60} мин.
            </p>
            <small>
              По последним запросам. Сверка реестра, повторы и перерывы между запусками могут увеличить срок.
            </small>
          </section>
        ))}
      {!r.registry.length && <p>Нет сведений о проходах реестра.</p>}
      {r.registry.map((g) => (
        <article className="panel" key={g.planYear + '-' + g.pass}>
          <h2>
            {g.planYear} · {g.pass === 1 ? 'Поиск планов' : 'Повторная сверка'}
          </h2>
          <p>
            {g.pages === 0 && g.warning
              ? 'Сохранённая опись'
              : g.finished
                ? 'Проход завершён'
                : r.status === 'running'
                  ? 'В работе'
                  : 'Проход не завершён'}{' '}
            · Страниц {g.pages} · Уникальных планов {g.found} · ЕИС{' '}
            {g.expected ?? (g.minimum != null ? 'не менее ' + g.minimum : 'нет точного числа')}
          </p>
          {g.pass === 1 && <p>Обработано документов за год · {g.processed}</p>}
          {g.warning && <p>{g.warning}</p>}
        </article>
      ))}
      {r.scopes.map((s) => (
        <article className="panel" key={s.planYear}>
          <h2>
            {s.planYear} · {s.complete ? 'Охват подтверждён' : 'Охват не подтверждён'}
          </h2>
          <p>{s.reason}</p>
          <p>
            Найдено {s.found} из {s.expected ?? 'неизвестного числа'} · Проверено {s.processed} · Пропущено{' '}
            {s.skipped} · Ожидают {s.pending} · На проверке {s.quarantined} · Ошибок {s.errors}
          </p>
        </article>
      ))}
      <ImportDetails key={r.id} id={r.id} />
    </>
  )
}
