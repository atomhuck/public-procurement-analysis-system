import { render, screen } from '@testing-library/react'
import { expect,test } from 'vitest'
import { ModelStatus } from './ModelStatus'

test('состояние одной темы не переносится на другую', () => {
  const versions = { scoring: 'hybrid-1', preferences: 'synthetic-1' }
  const { rerender } = render(<ModelStatus method="M4" fallback={null} versions={{
    ...versions, candidateId: 'approved', profileRevision: 3, positiveCount: 31, negativeCount: 35,
  }} />)
  expect(screen.getByText(/Подходящих примеров 31/)).toBeTruthy()
  rerender(<ModelStatus method="M3" fallback="insufficient" versions={versions} />)
  expect(screen.queryByText(/approved/)).toBeNull()
  expect(screen.getByText(/Недостаточно размеченных/)).toBeTruthy()
  rerender(<ModelStatus method="M3" fallback="model_unavailable" versions={versions} />)
  expect(screen.getByText(/Обученная версия недоступна/)).toBeTruthy()
})
