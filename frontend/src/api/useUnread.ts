import { useEffect, useState } from 'react'
import { api } from './client'
import { inboxRefreshMs, previewAutoRefresh } from './useJournal'

/** Обновляем число вне списка. Соседние события одного такта объединяем,
 * а завершившуюся запись во время чтения проверяем ещё раз после ответа. */
export function useUnread(path: string) {
  const [unread, set] = useState<number>()
  const section =
    path === '/notifications'
      ? 'list'
      : path.startsWith('/positions/')
        ? 'catalog'
        : path.split('/')[1] || 'catalog'
  useEffect(() => {
    if (section === 'list') {
      const receive = (e: Event) => set((e as CustomEvent<number>).detail)
      window.addEventListener('inbox-count', receive)
      return () => window.removeEventListener('inbox-count', receive)
    }
    const controller = new AbortController()
    let timer: number | undefined,
      reading = false,
      dirty = false
    async function read() {
      if (document.hidden || controller.signal.aborted || reading) return
      reading = true
      try {
        const result = await api<{ unread: number }>(
          '/notifications/unread-count',
          'GET',
          undefined,
          {},
          controller.signal,
        )
        if (!controller.signal.aborted) set(result.unread)
      } catch {
        if (!controller.signal.aborted && !previewAutoRefresh) set(undefined)
      } finally {
        reading = false
        // Новый таймер ставим после ответа, а ручная отметка имеет приоритет.
        if (dirty) {
          dirty = false
          queue()
        } else if (previewAutoRefresh) queue(inboxRefreshMs)
      }
    }
    function queue(delay = 0) {
      window.clearTimeout(timer)
      if (!document.hidden && !controller.signal.aborted) timer = window.setTimeout(read, delay)
    }
    function visibility() {
      queue()
    }
    function changed() {
      if (reading) dirty = true
      else queue()
    }
    queue()
    document.addEventListener('visibilitychange', visibility)
    window.addEventListener('read', changed)
    return () => {
      window.clearTimeout(timer)
      controller.abort()
      document.removeEventListener('visibilitychange', visibility)
      window.removeEventListener('read', changed)
    }
  }, [section])
  return unread
}
