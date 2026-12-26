import { test, expect } from 'vitest'
import { measure } from '../../tests/measure'
test('19-е наблюдение из двадцати, без удаления максимума', () => {
  expect(measure(Array.from({ length: 20 }, (_, i) => 20 - i))).toMatchObject({
    p50Ms: 10,
    p95Ms: 19,
    maxMs: 20,
  })
  expect(() => measure([])).toThrow()
})
