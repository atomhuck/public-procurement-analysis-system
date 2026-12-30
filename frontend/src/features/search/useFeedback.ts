import { useState } from 'react'
import { api } from '../../api/client'

export type Choice = 'suitable' | 'unsuitable' | 'uncertain' | 'clear'
export type Feedback = { value: Choice; priority: boolean; revision: number; updatedAt?: string }
export type Decision = { id: string; token: string; feedback: Feedback; archived?: boolean; change: (next: Feedback) => void }
type Intent = { value: Choice; priority: boolean; revision: number; key: string }
type Failure = { message: string; status?: number; current?: Feedback; intent: Intent }

/** Один ключ на отправку и все повторы после потери ответа. */
export function useFeedback({ id, token, feedback, archived, change }: Decision) {
  const [current, update] = useState(feedback)
  const [error, fail] = useState<Failure>()
  const [saving, wait] = useState(false)
  const [saved, confirm] = useState(false)

  async function send(intent: Intent) {
    wait(true)
    fail(undefined)
    confirm(false)
    try {
      const body = { contextToken: token, value: intent.value, priority: intent.priority, archived: archived || undefined }
      const result = await api<Feedback>('/search/feedback/' + id, 'PUT', body, {
        'Idempotency-Key': intent.key, 'If-Match': '"' + intent.revision + '"',
      })
      update(result)
      change(result)
      confirm(true)
    } catch (e) {
      const problem = e as Error & { status?: number; current?: Feedback }
      if (problem.current) {
        update(problem.current)
        change(problem.current)
      }
      fail({ message: problem.message, current: problem.current, status: problem.status, intent })
    } finally {
      wait(false)
    }
  }

  function choose(value: Choice, priority = false) {
    void send({ value, priority, revision: current.revision, key: crypto.randomUUID() })
  }

  return { current, error, saving, saved, choose, send, discard: () => fail(undefined) }
}
