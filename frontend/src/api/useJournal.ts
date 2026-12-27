import { useEffect, useState } from 'react'
import { useApi } from './client'
import type { Run } from './imports'

export const active = (run: Run) => run.status === 'running' || run.pending > 0

/** Новый интервал начинается с успешного ответа. Скрытая вкладка не копит повторы. */
export function useAutoRead<T>(path: string, ongoing: (data: T) => boolean, intervalMs = 10000) {
  const [revision, set] = useState(0)
  const state = useApi<T>(path, revision, true)
  const watch = !!state.data && ongoing(state.data) && !state.loading && !state.error
  useEffect(() => {
    if (!watch) return
    let timer: number | undefined
    let requested = false
    function refresh() {
      if (requested || document.hidden) return
      requested = true
      set((n) => n + 1)
    }
    function visibility() {
      window.clearTimeout(timer)
      if (!document.hidden) refresh()
    }
    if (!document.hidden) timer = window.setTimeout(refresh, intervalMs)
    document.addEventListener('visibilitychange', visibility)
    return () => {
      window.clearTimeout(timer)
      document.removeEventListener('visibilitychange', visibility)
    }
  }, [watch, state.data, path, intervalMs])
  return state
}

export { useAutoRead as useJournal }
