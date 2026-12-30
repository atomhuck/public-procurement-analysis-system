import { expect, test } from 'vitest'
import { fireEvent, render, screen } from '@testing-library/react'
import { ScoreBreakdown } from './ScoreBreakdown'

test('целые вклады и подсветка исходных букв без HTML', () => {
  const title = 'Съёмка <img src=x>'
  const factors = [
    { code: 'S', applicable: true, explanation: 'По смыслу', actualCode: '71.12', contribution: 55, fragments: [] },
    { code: 'L', applicable: true, explanation: 'Совпадение слов', contribution: 0,
      fragments: [{ start: 0, end: 5, text: 'Съёмк' }, { start: 0, end: 6, text: 'Съёмка' },
        { start: 8, end: 8, text: '' }, { start: 7, end: 200, text: 'bad' }, { start: 7, end: 10, text: 'подмена' }] },
    { code: 'O', applicable: false, explanation: 'Нет предпочтений', contribution: null, fragments: [] },
  ]
  const { container, rerender } = render(<ScoreBreakdown title={title} factors={factors} />)
  expect(screen.getByText('55')).toBeTruthy()
  expect(screen.getByText('0')).toBeTruthy()
  expect(container.querySelector('img')).toBeNull()
  expect(container.querySelector('mark')?.textContent).toBe('Съёмка')
  expect(container.textContent).not.toContain('подмена')
  expect(screen.getByText('Нет предпочтений').closest('details')?.open).toBe(false)
  fireEvent.click(screen.getByText('Не применяется · 1'))
  expect(screen.getByText('Нет предпочтений').closest('details')?.open).toBe(true)
  rerender(<ScoreBreakdown title={title} factors={[factors[0]]} />)
  expect(container.querySelector('mark')).toBeNull()
  expect(container.textContent).not.toContain('Не применяется')
})
