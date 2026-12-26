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
