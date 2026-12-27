import { useApi, type Profile, type Filters } from '../api/client'
import { Icon } from './Icon'
import { fields } from '../api/catalogFilters'
export function Profiles({ value, change }: { value?: string; change?: (v: string) => void }) {
  const { data } = useApi<Profile[]>('/profiles')
  return (
    <label>
      Направление
      <select
        key={change ? 'controlled' : data?.length}
        name="profile"
        value={change ? value : undefined}
        defaultValue={change ? undefined : value}
        onChange={change ? (e) => change(e.target.value) : undefined}
      >
        <option value="">Все направления</option>
        {data?.map((p) => (
          <option key={p.id} value={p.id}>
            {p.name}
          </option>
        ))}
      </select>
    </label>
  )
}

/** Все поля контролируются родителем. Закрытие панели не применяет изменённые значения. */
export function CatalogFilters({
  draft,
  set,
  reset,
}: {
  draft: Filters
  set: (k: string, v: string) => void
  reset: () => void
}) {
  return (
    <section className="panel filterPane">
      <div className="line">
        <strong>
          <Icon name="filters" /> Фильтры
        </strong>
        <button type="button" className="link" onClick={reset}>
          Сбросить
        </button>
      </div>
      <Profiles value={draft.profile || ''} change={(v) => set('profile', v)} />
      {[
        'year',
        'planYear',
        'minAmount',
        'maxAmount',
        'customer',
        'inn',
        'okpdPrefix',
        'exclude',
        'customerId',
      ].map((key) => (
        <label key={key}>
          {fields[key]}
          <input
            name={key}
            maxLength={160}
            inputMode={
              ['year', 'planYear', 'inn', 'customerId'].includes(key)
                ? 'numeric'
                : key.endsWith('Amount')
                  ? 'decimal'
                  : 'text'
            }
            value={draft[key] || ''}
            onChange={(e) => set(key, e.target.value)}
          />
        </label>
      ))}
      <button className="primary">Применить</button>
    </section>
  )
}
