import { useEffect, useState } from 'react'

export type Filters = Record<string, string>
export type Page<T> = { items: T[]; hasNext: boolean; page: number }
export type Profile = { id: string; name: string }
export type Position = {
  id: string
  title: string
  customerId: string
  customerName: string
  inn: string
  kpp: string
  planNumber: string
  version: number
  number: string
  plannedYear: number | null
  planYear: number
  amount: string | null
  reasons: string
  published: string | null
  printUrl: string | null
  cardUrl: string
  trackId: string | null
  trackState: string
  cancelled: boolean | null
  ikz: string
  stale: boolean
  currentVersion: number
  codes: Record<string, string> | string
  payments: Record<string, string>
  favorite: boolean
  kind: string
  basis: string
}
export type CatalogResult = Page<Position> & {
  summary: { positions: number; customers: number; total: string; missing: number }
  years: { plannedYear: number | null; quantity: number; width: string }[]
  coverage: { plans: number; outdated: number; loaded: string; lastRun: string }
}

/** Отдельный ключ создания остаётся у формы до успешного ответа. */
export async function api<T>(
  path: string,
  method = 'GET',
  body?: unknown,
  headers: Filters = {},
  signal?: AbortSignal,
): Promise<T> {
  const request: Filters = { ...headers }
  if (method !== 'GET') {
    request['X-CSRF-Token'] = (await api<{ token: string }>('/csrf')).token
    if (body !== undefined) request['Content-Type'] = 'application/json'
  }
  const response = await fetch('/api/v1' + path, {
    method,
    signal: method === 'GET' || (method === 'POST' && ['/search', '/search/reviews'].includes(path)) ? signal : undefined,
    headers: request,
    body: JSON.stringify(body),
  })
  if (response.status === 204) return undefined as T
  const value = await response.json()
  if (!response.ok)
    throw Object.assign(new Error(value.message || 'Ошибка запроса'), { status: response.status, current: value.current, code: value.code })
  return value
}

export type ReadFailure = { message: string; retry: () => void }

/** Путь отделяет разные выборки. При фоновом обновлении можно оставить последний снимок. */
export function useApi<T>(path: string, revision = 0, keep = false) {
  const [attempt, retry] = useState(0)
  const [state, set] = useState<{
    path: string
    data?: T
    error?: ReadFailure
    received?: number
    loading?: boolean
  }>({ path })
  useEffect(() => {
    if (!path) return
    const controller = new AbortController()
    set((old) =>
      keep && old.path === path ? { ...old, error: undefined, loading: true } : { path, loading: true },
    )
    api<T>(path, 'GET', undefined, {}, controller.signal)
      .then((data) => {
        if (!controller.signal.aborted) set({ path, data, received: Date.now() })
      })
      .catch((e) => {
        if (!controller.signal.aborted)
          set((old) => ({
            ...old,
            path,
            loading: false,
            error: { message: e.message, retry: () => retry((v) => v + 1) },
          }))
      })
    return () => controller.abort()
  }, [path, revision, attempt, keep])
  return state.path === path ? state : { path }
}

/** Не переводим рубли в число с плавающей точкой. */
export function money(value?: string | null) {
  if (value == null) return 'Не указано'
  const [whole, fraction = '00'] = value.split('.')
  return BigInt(whole).toLocaleString('ru-RU') + ',' + fraction.padEnd(2, '0') + ' ₽'
}

export function date(value?: string | null) {
  if (!value) return 'Не указано'
  return new Date(value).toLocaleString('ru-RU', {
    timeZone: 'Europe/Moscow',
    dateStyle: 'short',
    timeStyle: value.length > 10 ? 'short' : undefined,
  })
}

export function query(filters: Filters) {
  return new URLSearchParams(Object.entries(filters).filter(([, v]) => v?.trim())).toString()
}
