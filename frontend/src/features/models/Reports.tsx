import { useState } from 'react'
import { date, useApi } from '../../api/client'
import { State } from '../../components/States'
import { methods, origins, reason, stages, type Action, type Entry, type Evidence, type Version } from './model'

function number(value?: number) {
  return value == null ? 'Нет замера' : value.toLocaleString('ru-RU',{ maximumFractionDigits:4 })
}
function delta(value?: number, base?: number) {
  if (value == null || base == null) return 'Нет замера'
  return (value-base).toLocaleString('ru-RU',{ maximumFractionDigits:4, signDisplay:'exceptZero' })
}

export function Measures({ data }: { data: Evidence }) {
  const { metrics, formula, active, performance } = data
  return <>
    <p>Независимая проверка · подходят {data.positive ?? '—'} · не подходят {data.negative ?? '—'}
      {' · '}заказчиков {data.customers ?? '—'}</p>
    {metrics ? <>
      <p className="caption">A — действующая версия на момент проверки. Разницы округлены для показа.</p>
      {(['ndcg','recall'] as const).map(key =>
        <div className="model-measure" key={key}>
          <strong>{key === 'ndcg' ? 'nDCG@10' : 'Recall@50'} · {number(metrics[key])}</strong>
          <div>M3 · {number(formula?.[key])}　 Δ к M3 · {delta(metrics[key], formula?.[key])}</div>
          <div>A · {number(active?.[key])}　 Δ к A · {delta(metrics[key], active?.[key])}</div>
        </div>)}
    </> : <p>Нет замера качества.</p>}
    <p>{performance ? 'За 2 с на ' + number(performance.positions) + ' позиций · ' +
      performance.withinTwoSeconds + ' из ' + performance.attempts : 'Нет замера скорости.'}</p>
    {data.parity != null && <p>{data.parity ? 'Порядок совпал с эталоном.' : 'Порядок расходится с эталоном.'}</p>}
  </>
}

export function VersionCard({ version, busy, prepare }: {
  version: Version
  busy: boolean
  prepare: (action: Action, version: Version, data: Evidence, trigger: HTMLButtonElement) => void
}) {
  const { candidateId, state, reportId, result, method, origin, previous } = version
  const { data, error } = useApi<Evidence>('/models/candidates/' + candidateId)
  const approved = reportId && result === 'ready' && origin === 'expert'
  const rollback = state === 'retired' && previous
  const allowed = approved && (state === 'ready' || rollback)
  return <article className="panel" id={'version-' + candidateId} tabIndex={-1}>
    <h3>{method} · {methods[method]}</h3>
    <strong>{stages[state]}</strong>
    <div className="caption">Версия {candidateId}</div>
    <div className="caption">{origins[origin]} · Срез {date(version.cutoff)} МСК</div>
    {reportId && <div className="caption">Протокол {reportId}</div>}
    {result && result !== 'ready' && <p className="model-warning">{reason(result)}</p>}
    {state === 'blocked' && <p>{reason('blocked')}</p>}
    {(state === 'ready' || previous) && !allowed && <p>Допуска к смене нет. Доступна базовая формула M3.</p>}
    {data ? <Measures data={data} /> : <State error={error} />}
    {allowed && data && <button disabled={busy}
      onClick={e => prepare(rollback ? 'rollback' : 'activate', version, data, e.currentTarget)}>
      {rollback ? 'Вернуть предыдущую версию ' : 'Включить '}{method}
    </button>}
  </article>
}

const actions: Record<string,string> = {
  activate:'Включение', disable:'Отключение', rollback:'Возврат', block:'Блокировка',
}

export function History({ profile, name, revision, versions }: {
  profile: string; name: string; revision: number; versions: Version[]
}) {
  const [pages, set] = useState<number[]>([])
  const before = pages.at(-1)
  const path = '/models/profiles/' + profile + '/history' + (before ? '?before=' + before : '')
  const { data, error } = useApi<Entry[]>(path, revision)
  if (!data) return <State error={error} />
  return <section className="panel" aria-label="История профиля">
    <h2>История профиля · {name}</h2>
    {!data.length && <p>Нет записей о смене версии.</p>}
    {data.map(entry => {
      const version = versions.find(v => v.candidateId === (entry.candidateId ?? entry.previousId))
      return <article key={entry.revision} className="model-entry">
        <strong>{actions[entry.action]} · {entry.result === 'applied' ? 'Применено' : 'Отклонено'}</strong>
        <div><time dateTime={entry.recordedAt}>{date(entry.recordedAt)} МСК</time>
          {' · '}{entry.actor === 'owner' ? 'Владелец' : 'Система'} · Ревизия {entry.revision}</div>
        <div>{entry.previousId ?? 'M3'} → {entry.candidateId ?? 'M3'}</div>
        {entry.reason && <p>{reason(entry.reason)}</p>}
        {version?.reportId && <a href={'#version-' + version.candidateId}>Протокол {version.reportId}</a>}
      </article>
    })}
    <div className="options">
      {before && <button onClick={() => set(pages.slice(0,-1))}>Новые записи</button>}
      {data.length === 25 && <button onClick={() => set([...pages, data[24].revision])}>Старые записи</button>}
    </div>
  </section>
}
