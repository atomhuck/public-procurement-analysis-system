import { SemanticSearch, previousSearch, returnToRules } from '../features/search/SemanticSearch'
import { Drawer, useCompact } from '../components/Drawer'
import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useLocation, useSearchParams } from 'react-router-dom'
import { State, Title } from '../App'
import { previewAutoRefresh, useAutoRead } from '../api/useJournal'
import { query, type CatalogResult } from '../api/client'
import { fields, draftFrom } from '../api/catalogFilters'
import { Icon } from '../components/Icon'
import { CatalogFilters } from '../components/CatalogFilters'
import { CatalogResults } from '../components/CatalogResults'

/** Метка меняет только одно применённое условие. При возврате читаем адрес заново. */
export default function Catalog() {
  const url = useLocation()
  const [mode, choose] = useState(() => previousSearch(url.key))
  const selectedMode = mode?.key === url.key ? mode.kind : undefined
  const rules = () => {
    choose(undefined)
    const shared = returnToRules(url.key, params)
    if (shared) set(shared)
  }
  const modes = (
    <div role="group" aria-label="Режим поиска" className="searchModes">
      <button aria-pressed={!selectedMode} onClick={rules}>По правилам</button>
      <button title="Поиск по названию без обязательных слов. Сохраняются годы, суммы, ОКПД2, исключения и ID заказчика." aria-pressed={selectedMode === 'semantic'} onClick={() => choose({key: url.key, kind: 'semantic'})}>По смыслу</button>
      <button title="Направление влияет на порядок. Префикс ОКПД2 и исключения остаются обязательными."
        aria-pressed={selectedMode === 'hybrid'} onClick={() => choose({key: url.key, kind: 'hybrid'})}>По профилю</button>
    </div>
  )
  const [params, set] = useSearchParams()
  const [draft, change] = useState(() => draftFrom(params))
  const preserve = useRef(false)
  const [open, toggle] = useState(false)
  const [invalid, warn] = useState('')
  const { data, error } = useAutoRead<CatalogResult>(selectedMode ? '' : '/catalog' + url.search, () => previewAutoRefresh, 30000)
  useEffect(() => {
    if (!preserve.current) change(draftFrom(params))
    preserve.current = false
    warn('')
  }, [params])
  function apply(event: FormEvent) {
    event.preventDefault()
    const [min, max] = [draft.minAmount, draft.maxAmount].map((s) =>
      s?.trim().replaceAll(' ', '').replace(',', '.'),
    )
    if (
      [min, max].some((s) => s && !/^\d{1,18}(?:\.\d{1,2})?$/.test(s)) ||
      (min && max && Number(min) > Number(max))
    ) {
      toggle(true)
      warn('Проверьте границы суммы в рублях')
      return
    }
    warn('')
    set(query({ ...draft, sort: params.get('sort') || '' }))
    toggle(false)
  }
  function reset() {
    warn('')
    change({})
    set({})
    toggle(false)
  }
  const compact = useCompact(1279)
  useEffect(() => toggle(false), [compact])
  if (selectedMode) return <>{modes}<SemanticSearch key={selectedMode} mode={selectedMode} rules={rules} /></>
  const filters = (
    <form id="filters" className="visible" onSubmit={apply}>
      <CatalogFilters draft={draft} set={(key, value) => change({ ...draft, [key]: value })} reset={reset} />
      {invalid && (
        <p id="hint" role="alert">
          {invalid}
        </p>
      )}
    </form>
  )
  const active = Object.entries(draftFrom(params))
  return (
    <>
      {modes}
      <form id="lookup" onSubmit={apply}>
        <Icon name="search" />
        <input
          type="search"
          aria-label="Предмет закупки"
          placeholder="Предмет закупки"
          value={draft.q || ''}
          onChange={(e) => change({ ...draft, q: e.target.value })}
        />
        <button className="primary">Найти</button>
      </form>
      <Title
        action={
          <Link id="subscribe" state={{ from: '/' + url.search }} to={'/subscriptions?new=1&' + params}>
            <span>
              <Icon name="subscribe" />
              Создать подписку
            </span>
          </Link>
        }
      >
        Каталог позиций
      </Title>
      <div className="catalogGrid">
        {compact
          ? open && (
              <Drawer mode="filters" close={() => toggle(false)}>
                {filters}
              </Drawer>
            )
          : filters}
        <section className="listing">
          <div className="line">
            <button className="toggleFilters" aria-expanded={open} onClick={() => toggle(!open)}>
              <Icon name="filters" />
              Фильтры
            </button>
            <select
              aria-label="Сортировка"
              value={params.get('sort') || 'dateDesc'}
              onChange={(e) => {
                params.set('sort', e.target.value)
                params.delete('page')
                set(params)
              }}
            >
              <option value="dateDesc">Сначала свежие</option>
              <option value="dateAsc">Сначала ранние</option>
              <option value="amountDesc">Сначала дорогие</option>
              <option value="amountAsc">Сначала дешёвые</option>
            </select>
          </div>
          <div id="chips">
            {active.map(([k, v]) => (
              <button
                key={k}
                aria-label={'Убрать условие ' + fields[k] + ' ' + v}
                onClick={() => {
                  preserve.current = true
                  change({ ...draft, [k]: '' })
                  params.delete(k)
                  params.delete('page')
                  set(params)
                }}
              >
                {fields[k]} · {v}
                <Icon name="close" />
              </button>
            ))}
          </div>
          {data && error && <State error={error} />}
          {data ? <CatalogResults result={data} /> : <State error={error} />}
        </section>
      </div>
    </>
  )
}
