import type { ReactNode } from 'react'

type Fragment = { start: number; end: number; text: string }
export type Factor = {
  code: string
  explanation: string
  applicable: boolean
  contribution: number | null
  actualCode?: string
  fragments: Fragment[]
}

function highlight(title: string, parts: Fragment[]) {
  // Смещения относятся к исходной строке UTF-16. Вставляем только текст из заголовка.
  const chunks: ReactNode[] = []
  let cursor = 0
  for (const { start, end, text } of parts.sort((a,b) => a.start-b.start || b.end-a.end)) {
    if (start < cursor || end <= start || end > title.length || text !== title.slice(start,end)) continue
    chunks.push(title.slice(cursor,start), <mark key={start}>{title.slice(start,end)}</mark>)
    cursor = end
  }
  return [...chunks, title.slice(cursor)]
}

export function ScoreBreakdown({ title, factors, ranked }: { title: string; factors: Factor[]; ranked?: boolean }) {
  const active = factors.filter(f => f.applicable)
  const skipped = factors.filter(f => !f.applicable)
  const fragments = active.flatMap(f => f.fragments)
  return (
    <section className="breakdown" aria-label={ranked ? 'Признаки модели' : 'Вклад факторов'}>
      {!!fragments.length && <p>{highlight(title, fragments)}</p>}
      {active.map(f => (
        <div key={f.code} className="factor">
          <span>{f.explanation}{f.actualCode && ' · ' + f.actualCode}</span>
          {!ranked && f.contribution != null && <>
            <strong>{f.contribution}</strong>
            <meter min="0" max="100" value={f.contribution} aria-label={f.code} />
          </>}
        </div>
      ))}
      {!!skipped.length && <details>
        <summary>Не применяется · {skipped.length}</summary>
        {skipped.map(f => <p key={f.code}>{f.explanation}</p>)}
      </details>}
    </section>
  )
}
