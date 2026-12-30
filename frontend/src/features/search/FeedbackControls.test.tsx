import { afterEach, expect, test, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { FeedbackControls } from './FeedbackControls'

const initial = { value: 'clear' as const, priority: false, revision: 0 }
const suitable = { value: 'suitable', priority: true, revision: 1 }
const button = (name: string) => screen.getByRole('button', { name })
const click = (name: string) => fireEvent.click(button(name))
afterEach(() => { cleanup(); vi.unstubAllGlobals() })

function setup(archived = false) {
  const put = vi.fn<(options: RequestInit) => Promise<Response>>()
  vi.stubGlobal('fetch', vi.fn(async (url: string, options: RequestInit) => {
    if (url.endsWith('csrf')) return Response.json({ token: 'test' })
    expect(url).toBe('/api/v1/search/feedback/1')
    return put(options)
  }))
  const change = vi.fn()
  render(<FeedbackControls id="1" token="token" feedback={initial} archived={archived} change={change} />)
  return { put, change }
}

test('повтор после обрыва сохраняет ключ, снятие приоритета оставляет положительный ответ', async () => {
  const { put, change } = setup()
  put.mockRejectedValueOnce(new Error('Нет сети')).mockResolvedValueOnce(Response.json(suitable))
    .mockResolvedValueOnce(Response.json({ ...suitable, priority: false, revision: 2 }))
  click('Приоритетная')
  expect((await screen.findByRole('alert')).textContent).toContain('Нет сети')
  click('Повторить сохранение')
  await waitFor(() => expect(change).toHaveBeenCalledTimes(1))
  expect(put.mock.calls[0][0].headers).toEqual(put.mock.calls[1][0].headers)
  expect(button('Подходит').getAttribute('aria-pressed')).toBe('true')
  click('Приоритетная')
  await waitFor(() => expect(change).toHaveBeenCalledTimes(2))
  expect(JSON.parse(String(put.mock.calls[2][0].body))).toEqual({
    contextToken: 'token', value: 'suitable', priority: false,
  })
})

test('конфликт сохраняет черновик и требует явного решения', async () => {
  const { put } = setup()
  put.mockResolvedValueOnce(Response.json({ message: 'Уже изменено', current: suitable }, { status: 409 }))
    .mockResolvedValueOnce(Response.json({ value: 'unsuitable', priority: false, revision: 2 }))
  click('Не подходит')
  await screen.findByRole('alert')
  expect(button('Приоритетная').getAttribute('aria-pressed')).toBe('true')
  click('Применить мой выбор')
  await waitFor(() => expect(button('Не подходит').getAttribute('aria-pressed')).toBe('true'))
  expect(put.mock.calls[1][0].headers).toMatchObject({ 'If-Match': '"1"' })
})

test('архивное решение можно только снять', async () => {
  const { put } = setup(true)
  expect(screen.queryByText('Подходит')).toBeNull()
  put.mockResolvedValueOnce(Response.json({ message: 'Обновите список' }, { status: 410 }))
  click('Сбросить оценку')
  await screen.findByRole('alert')
  expect(JSON.parse(String(put.mock.calls[0][0].body)).archived).toBe(true)
  expect(screen.queryByText('Повторить сохранение')).toBeNull()
})
