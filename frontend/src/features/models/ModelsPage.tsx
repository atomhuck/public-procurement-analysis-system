import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, date, useApi, type Profile } from '../../api/client'
import { State } from '../../components/States'
import { SearchStatus } from '../search/SearchStatus'
import { ConfirmSwitch, type Review } from './ConfirmSwitch'
import { History, VersionCard } from './Reports'
import { Jobs, running, Training } from './Training'
import { command, methods, type Action, type Details, type Evidence, type Intent, type Overview,
  type ProfileState, type Version } from './model'
import './models.css'

function errorText(error: unknown, login = false) {
  switch ((error as {status?:number}).status) {
    case 403: return login ? 'Не удалось войти. Проверьте секрет владельца.' : 'Сессия владельца завершена. Войдите снова.'
    case 409: return 'Состояние профиля изменилось или действие недоступно. Обновите решение по текущим данным.'
    case 410: return 'Время подтверждения истекло. Проверьте версию ещё раз.'
    case 429: return 'Слишком много попыток. Повторите вход через минуту.'
    default: return 'Не удалось получить подтверждение сервера. Проверьте состояние профиля перед повтором.'
  }
}

function ProfilePanel({ current, name, owner, reset }: {
  current: ProfileState; name: string; owner: boolean; reset: (message: string) => void
}) {
  const [revision, refresh] = useState(0)
  const [review, show] = useState<Review>()
  const [busy, wait] = useState(false)
  const [message, notify] = useState('')
  const [problem, fail] = useState('')
  const { profile } = current
  const { data, error, loading } = useApi<Details>(owner ? '/models/profiles/' + profile : '', revision, true)
  const active = data?.profiles[0] ?? current

  // Задание переживает закрытие вкладки. При возврате читаем его вместе с текущим указателем.
  useEffect(() => {
    if (!owner || busy || review || loading || error) return
    if (data && !data.owner) return reset(errorText({ status:403 }))
    const update = () => { if (!document.hidden) refresh(n => n+1) }
    const timer = data?.runs.some(running) ? window.setTimeout(update, 2500) : undefined
    document.addEventListener('visibilitychange', update)
    return () => {
      window.clearTimeout(timer)
      document.removeEventListener('visibilitychange', update)
    }
  }, [owner, busy, review, data, error, loading, reset])

  async function perform(task: () => Promise<string>) {
    if (busy) return
    wait(true)
    fail('')
    notify('')
    try {
      const result = await task()
      notify(result)
      if (result) refresh(n => n+1)
    } catch (e) {
      show(undefined)
      if ((e as {status?:number}).status === 403) reset(errorText(e))
      else {
        fail(errorText(e))
        refresh(n => n+1)
      }
    } finally { wait(false) }
  }

  function prepare(action: Action, version: Version | undefined, evidence: Evidence | undefined, trigger: HTMLButtonElement) {
    void perform(async () => {
      const intent = await command<Intent>(profile, active.revision, 'intents', {
        action, candidateId:version?.candidateId ?? null, reportId:version?.reportId ?? null,
      })
      // Разрешение одноразовое. При потере первого ответа открыть новую сводку.
      if (!intent.permission || intent.profile !== profile || intent.revision !== active.revision ||
          intent.action !== action || intent.previousId !== active.candidateId ||
          intent.candidateId !== (version?.candidateId ?? null)) throw { status:409 }
      show({ intent, evidence, trigger, name, currentMethod:active.method })
      return ''
    })
  }
  function finish(outcome: 'cancel' | 'confirm' | 'expired') {
    const { intent } = review!
    void perform(async () => {
      if (outcome === 'expired') throw { status:410 }
      const { intentId, permission } = intent
      await command(profile, intent.revision, outcome, outcome === 'cancel' ? {intentId} : {intentId, permission})
      show(undefined)
      return outcome === 'cancel' ? 'Смена версии отменена.' : 'Решение сохранено. Новые запросы используют ' + intent.method + '.'
    })
  }

  if (owner && (error || !data?.owner)) return <State error={error} />
  return <>
    <div id="model-status" tabIndex={-1}>
      {problem && <p className="model-warning" role="alert">{problem}</p>}
      <div role="status">{message}</div>
    </div>
    <div className="model-grid">
      <section className="model-current panel" aria-label="В поиске">
        <h2>{name} · В поиске</h2>
        <strong>{active.method} · {methods[active.method]}</strong>
        <div>{active.candidateId ? 'Версия ' + active.candidateId : 'Обученная версия не включена.'}</div>
        <div>Ревизия {active.revision}{active.activated && ' · С ' + date(active.activated) + ' МСК'}</div>
        <SearchStatus />
        {owner && active.candidateId && <button disabled={busy}
          onClick={e => prepare('disable',undefined,undefined,e.currentTarget)}>Отключить и вернуть M3</button>}
      </section>
      <section className="panel">
        <h2>Оценки позиций · {active.positive + active.negative}</h2>
        <div>Подходят {active.positive}, из них приоритетных {active.priority} · Не подходят {active.negative}</div>
        <div>Отложено {active.deferred}</div>
        {owner && data && <Training data={data} busy={busy} start={(datasetId, method) => perform(async () => {
          await command(profile, active.revision, 'runs', { datasetId, method })
          return 'Задание принято. Выдача не изменилась.'
        })} />}
      </section>
    </div>
    {owner && data && <>
      <p className="model-info">Обучение сохраняет действующую версию. Для смены нужно отдельное подтверждение.</p>
      <Jobs runs={data.runs} />
      <h2>Версии и проверка качества</h2>
      <details className="model-rules">
        <summary>Условия допуска и смысл метрик</summary>
        <p>Нужно не менее 30 подходящих и 30 неподходящих позиций в независимой экспертной проверке,
          5 планов и 3 заказчиков.</p>
        <p>Качество порядка первой десятки (nDCG@10) должно вырасти минимум на 0,03 к M3
          и не снизиться к действующей версии. Полнота первых 50 позиций (Recall@50)
          может снизиться максимум на 0,02 к каждой из них.</p>
        <p>Нужны совпадение порядка с эталоном и не менее 19 из 20 запросов за 2 секунды
          на 100 000 позиций. Сервер проверяет совместимость и полные значения метрик.</p>
      </details>
      {!data.versions.length && <p>Обученных версий пока нет.</p>}
      <div className="model-grid">
        {data.versions.map(v => <VersionCard key={v.candidateId} version={v} busy={busy} prepare={prepare} />)}
      </div>
      <History key={active.revision} profile={profile} name={name} revision={active.revision} versions={data.versions} />
    </>}
    {review && <ConfirmSwitch review={review} busy={busy} finish={finish} />}
  </>
}

export default function ModelsPage() {
  const [params, set] = useSearchParams()
  const [revision, refresh] = useState(0)
  const [busy, wait] = useState(false)
  const [problem, fail] = useState('')
  const names = useApi<Profile[]>('/profiles')
  const {data, error} = useApi<Overview>('/models/profiles', revision)
  const until = data?.expiresAt
  function reset(message: string) {
    fail(message)
    refresh(n => n+1)
  }
  useEffect(() => {
    if (!until) return
    const timer = window.setTimeout(() => reset(errorText({status:403})), Date.parse(until) - Date.now())
    return () => window.clearTimeout(timer)
  }, [until])

  async function session(secret?: string) {
    wait(true)
    try {
      if (secret === undefined) await api('/models/owner-session','DELETE')
      else await api('/models/owner-session','POST',{secret})
      // Любая следующая запись получает новый CSRF через api().
      reset('')
    } catch (e) { reset(errorText(e, secret !== undefined)) }
    finally { wait(false) }
  }

  if (!data || !names.data) return <State error={error ?? names.error} />
  const id = params.get('profile') ?? 'schemes'
  const selected = data.profiles.find(p => p.profile === id) ?? data.profiles[0]
  const name = (key: string) => names.data!.find(p => p.id === key)?.name ?? key
  return <section className="models">
    <div className="line"><h1>Модели</h1><Link to={'/?profile=' + selected.profile}>К каталогу →</Link></div>
    <div className="line model-session">
      <label>Профиль
        <select value={selected.profile} onChange={e => set({profile:e.target.value})}>
          {data.profiles.map(p => <option data-model-profile={p.profile} value={p.profile} key={p.profile}>{name(p.profile)}</option>)}
        </select>
      </label>
      {data.owner ? <div className="model-fields">
        <span>Владелец · {until ? 'До ' + date(until) + ' МСК' : 'Вход на 5 минут'}</span>
        <button disabled={busy} onClick={() => session()}>Выйти</button>
      </div> : data.configured ? <form className="model-fields" autoComplete="off" onSubmit={e => {
        e.preventDefault()
        const input = e.currentTarget.elements.namedItem('secret') as HTMLInputElement
        void session(input.value)
        input.value = ''
      }}>
        <label>Секрет владельца<input type="password" name="secret" autoComplete="off" maxLength={256} required /></label>
        <button disabled={busy}>Войти</button>
      </form> : <p>Владелец не настроен. Создайте секрет локально и укажите файл проверки в MODEL_OWNER_FILE.</p>}
    </div>
    {problem && <p className="model-warning" role="alert">{problem}</p>}
    <ProfilePanel key={selected.profile} current={selected} name={name(selected.profile)} owner={data.owner} reset={reset} />
  </section>
}
