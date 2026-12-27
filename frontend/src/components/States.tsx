import { useEffect, useState } from 'react'
import type { ReadFailure } from '../api/client'
/** Каркас не мигает на быстром запросе. Повтор касается только ошибочного ресурса. */
export function State({ error }: { error?: ReadFailure }) {
  const [slow, set] = useState(false)
  useEffect(() => {
    if (error) return
    const timer = setTimeout(() => set(true), 400)
    return () => clearTimeout(timer)
  }, [error])
  return error ? (
    <div role="alert" className="panel">
      {error.message} <button onClick={error.retry}>Повторить</button>
    </div>
  ) : (
    <p role="status" aria-atomic="true" className={slow ? 'skeleton' : ''}>
      Получаем данные…
    </p>
  )
}
