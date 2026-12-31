import { useEffect, useLayoutEffect, useRef } from 'react'
import { date } from '../../api/client'
import { Measures } from './Reports'
import type { Evidence, Intent } from './model'

export type Review = {
  intent: Intent
  trigger: HTMLButtonElement
  evidence?: Evidence
  name: string
  currentMethod: string
}

export function ConfirmSwitch({ review, busy, finish }: {
  review: Review
  busy: boolean
  finish: (outcome: 'cancel' | 'confirm' | 'expired') => void
}) {
  const { intent, evidence, name, currentMethod, trigger } = review
  const { method, action, previousId, candidateId, expiresAt } = intent
  const dialog = useRef<HTMLDialogElement>(null)
  const cancel = useRef<HTMLButtonElement>(null)
  useLayoutEffect(() => {
    const node = dialog.current!
    node.showModal()
    cancel.current!.focus()
    return () => {
      node.close()
      queueMicrotask(() => {
        if (trigger.isConnected && !trigger.disabled) trigger.focus()
        else document.getElementById('model-status')?.focus()
      })
    }
  }, [trigger])
  useEffect(() => {
    if (busy) return
    const timer = window.setTimeout(() => finish('expired'), Date.parse(expiresAt) - Date.now())
    return () => window.clearTimeout(timer)
  }, [busy, expiresAt, finish])
  const label = { activate:'включение ' + method, rollback:'возврат ' + method, disable:'отключение' }[action]

  return <dialog ref={dialog} className="model-dialog" aria-labelledby="model-switch"
    onCancel={e => { e.preventDefault(); finish('cancel') }}
    onClick={e => { if (e.target === e.currentTarget) finish('cancel') }}>
    <div className="panel">
      <h2 id="model-switch">Подтвердить {label}?</h2>
      <strong>{name}</strong>
      <p>Сейчас · {currentMethod} {previousId}</p>
      <p>После подтверждения · {method} {candidateId}</p>
      {evidence ? <>
        <p>Сервер проверил допуск этой версии и совместимость с профилем.</p>
        <Measures data={evidence} />
      </> : <p>Профиль вернётся к базовой формуле. Оценки и история сохранятся.</p>}
      <p>Изменится порядок новых поисков «По профилю» только в этом направлении. Подписки не изменятся.</p>
      <div className="caption">Решение доступно до {date(expiresAt)} МСК</div>
      <div className="options">
        <button ref={cancel} disabled={busy} onClick={() => finish('cancel')}>Отмена</button>
        <button className="primary" disabled={busy} onClick={() =>
          finish(Date.now() < Date.parse(expiresAt) ? 'confirm' : 'expired')}>Подтвердить {label}</button>
      </div>
    </div>
  </dialog>
}
