import { test, expect } from 'vitest'
import { money, date, query } from './client'

test('точность копеек и неизвестная сумма', () => {
  expect(money('9007199254740993.01').replace(/\s/g, '')).toBe('9007199254740993,01₽')
  expect(money(null)).toBe('Не указано')
  expect(money('0.00')).toContain('0,00')
})
test('независимые годы, кириллица и московское время', () => {
  const filters = { year: '2027', planYear: '2026', q: 'Схемы' }
  expect(Object.fromEntries(new URLSearchParams(query(filters)))).toEqual(filters)
  expect(date('2026-12-31T22:00:00Z')).toContain('01.01.')
})

import { vi, afterEach } from 'vitest'
import { api } from './client'
afterEach(() => vi.unstubAllGlobals())
test.each([400, 503])('Ответ %i сохраняет пояснение', async (status) => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(Response.json({ message: 'Ошибка чтения' }, { status })))
  await expect(api('/catalog')).rejects.toThrow('Ошибка чтения')
})
test('Отмена GET не затрагивает ключ записи', async () => {
  const fetch = vi
    .fn()
    .mockResolvedValueOnce(Response.json({}))
    .mockResolvedValueOnce(Response.json({ token: 'csrf' }))
    .mockResolvedValueOnce(Response.json({}))
  vi.stubGlobal('fetch', fetch)
  const stop = new AbortController()
  await api('/catalog', 'GET', undefined, {}, stop.signal)
  stop.abort()
  await api('/subscriptions', 'POST', {}, { 'Idempotency-Key': 'key' }, stop.signal)
  expect(fetch.mock.calls[0][1].signal.aborted).toBe(true)
  expect(fetch.mock.calls[2][1].signal).toBeUndefined()
  expect(fetch.mock.calls[2][1].headers).toMatchObject({ 'Idempotency-Key': 'key', 'X-CSRF-Token': 'csrf' })
})
