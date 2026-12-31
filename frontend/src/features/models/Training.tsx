import { useState } from 'react'
import { date } from '../../api/client'
import { methods, origins, reason, stages, type Details, type Run } from './model'

export function running(run: Run) {
  return ['queued','training','validating'].includes(run.stage)
}

export function Training({ data, busy, start }: {
  data: Details
  busy: boolean
  start: (datasetId: string, method: string) => void
}) {
  const [selected, choose] = useState('')
  const [method, select] = useState('all')
  const dataset = data.datasets.find(d => d.datasetId === selected) ?? data.datasets[0]
  if (!dataset) return <p>Нет доступных срезов. Отметьте подходящие и неподходящие позиции в каталоге.
    Попросите координатора подготовить локальный срез командой export.</p>
  return <form className="training" onSubmit={e => { e.preventDefault(); start(dataset.datasetId, method) }}>
    <label>Срез для обучения
      <select value={dataset.datasetId} onChange={e => choose(e.target.value)}>
        {data.datasets.map(d => <option key={d.datasetId} value={d.datasetId}>
          {date(d.cutoff)} МСК · {origins[d.origin]} · {d.datasetId}
        </option>)}
      </select>
    </label>
    <div>Контрольных групп {dataset.groups} · Новых решений после среза {dataset.newDecisions ?? 'неизвестно'}</div>
    {dataset.origin !== 'expert' && <div>Для рабочего допуска нужна независимая экспертная разметка.</div>}
    {dataset.groups < 5 && <div>Для допуска нужно не менее пяти независимых планов.</div>}
    <div className="model-fields">
      <label>Метод обучения
        <select value={method} onChange={e => select(e.target.value)}>
          {['all','M4','M5','M6'].map(m =>
            <option key={m} value={m}>{m === 'all' ? methods[m] : m + ' · ' + methods[m]}</option>)}
        </select>
      </label>
      <button className="primary" disabled={busy || data.runs.some(running)}>Запустить обучение</button>
    </div>
  </form>
}

export function Jobs({ runs }: { runs: Run[] }) {
  return <section className="panel" aria-label="Задания">
    <h2>Последние задания</h2>
    <div aria-live="polite">
      {!runs.length && <p>В этом профиле ещё нет запусков.</p>}
      {runs.map(run => <article key={run.runId} className="model-entry">
        <strong>{stages[run.stage]}</strong> · {run.method === 'all' ? methods.all : run.method}
        <div className="caption">Задание {run.runId} · Срез {run.datasetId}</div>
        <div>Создано {date(run.createdAt)} МСК · Обновлено {date(run.updatedAt)} МСК</div>
        {Object.entries(run.progress).map(([m,status]) => <div key={m}>{m} · {stages[status]}</div>)}
        {run.reason && <p>{reason(run.reason)}</p>}
      </article>)}
    </div>
  </section>
}
