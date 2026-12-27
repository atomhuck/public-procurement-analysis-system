import type { Filters, Page } from './client'
/** Сводка и детализация загружаются независимо. */
export type Run = {
  id: string
  status: string
  started: string
  finished: string | null
  mode: string
  years: string
  pages: number
  processed: number
  expected: number | null
  found: number
  pending: number
  discoveryWarning: string | null
  note: string | null
}
export type Scope = Pick<Run, 'found' | 'expected' | 'processed' | 'pending'> & {
  planYear: number
  reason: string
  complete: boolean
  skipped: number
  errors: number
  quarantined: number
}
export type Receipt = {
  deliveryId: string
  planNumber: string | null
  planYear: number
  version: number | null
  messageType: string
  status: string
  provider: string
  attempts: number
  reason: string | null
  received: string
  failures: number
}
export type Detail = Run & {
  observedAt: string
  estimates?: { planYear: number; remaining: number; intervalSeconds: number; remainingSeconds: number }[]
  source: { blocked: boolean }
  registry: {
    pass: number
    planYear: number
    pages: number
    found: number
    minimum: number | null
    expected: number | null
    processed: number
    finished: boolean
    warning: string | null
  }[]
  scopes: Scope[]
}
export type DocumentRow = {
  id: string
  planNumber: string
  version: number
  outcome: string
  note: string | null
  provider: string
}
export type Journal = Page<Run> & {
  source: { blocked: boolean }
  schedule: { localDay: string; status: string }[]
  coverage: {
    planYear: number
    state: string
    lastComplete: string
    lastLoaded: string
    lastPartial: string
  }[]
}
export const labels: Filters = {
  eis: 'ЕИС',
  demo: 'Демонстрация',
  other: 'Другой канал',
  revisionSeen: 'Наблюдение',
  snapshot: 'Редакция',
  scopeClosed: 'Итог года',
  failed: 'Попытки исчерпаны',
  pending: 'Ожидание',
  retry: 'Повтор',
  done: 'Обработано',
  running: 'Идёт сбор',
  ok: 'Готово',
  partial: 'Частично',
  error: 'Ошибка',
  added: 'Добавлен',
  updated: 'Обновлён',
  skipped: 'Пропущен',
  quarantine: 'На проверке',
  discover: 'Поиск',
  file: 'Из файла',
  plan: 'По номеру',
}
