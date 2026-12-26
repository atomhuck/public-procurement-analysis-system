import { useSearchParams } from 'react-router-dom'
export function Pager({ page, hasNext }: { page: number; hasNext: boolean }) {
  const [params, set] = useSearchParams()
  function go(p: number) {
    params.set('page', String(p))
    set(params)
  }
  if (page === 1 && !hasNext) return null
  return (
    <div className="pager">
      <button disabled={page <= 1} onClick={() => go(page - 1)}>
        Назад
      </button>
      Страница {page}
      <button disabled={!hasNext} onClick={() => go(page + 1)}>
        Далее
      </button>
    </div>
  )
}
