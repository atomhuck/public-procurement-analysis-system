import { useState } from 'react'
import { CoverageLine, ModelStatus, type ModelVersions } from './ModelStatus'
import type { Coverage } from './SearchStatus'

type Item = { key: string; title: string }
export type Comparison = {
  methods: Record<string, Item[]>
  unavailable: string[]
  coverage?: Coverage
  configuredMethod?: string
  effectiveMode?: string
  fallbackReason?: string | null
  versions?: ModelVersions
}

function blindOrder(items: Item[]) {
  const shuffled = [...items]
  for (let i = shuffled.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1))
    const item = shuffled[i]
    shuffled[i] = shuffled[j]
    shuffled[j] = item
  }
  return shuffled
}

export function ComparisonPanel({ data, close, profileName }: { data: Comparison; close: () => void; profileName?: string }) {
  const [help, explain] = useState(false)
  const [blind, hide] = useState(false)
  const methods = Object.keys(data.methods)
  const items = [...new Map(Object.values(data.methods).flat().map(x => [x.key, x])).values()]
  const [cards] = useState(() => blindOrder(items))
  return <section className="comparison panel">
    <div className="options">
      <button aria-pressed={blind} onClick={() => hide(!blind)}>Слепая оценка</button>
      {!blind && <button aria-expanded={help} onClick={() => explain(!help)}>Методы ВКР</button>}
      <button onClick={close}>Закрыть сравнение</button>
    </div>
    {blind ? <section aria-label="Слепая оценка">
      <h2>Слепая оценка</h2>
      <p>Порядок случайный. Для независимой разметки используйте отдельное задание эксперта.</p>
      {cards.map(x => <article key={x.key}><h3>{x.title}</h3><span>{x.key}</span></article>)}
    </section> : <>
      {help && <section aria-label="Методы ВКР">
        <h2>Методы ВКР</h2>
        <dl>
          <dt>M1 · Правила</dt><dd>Обязательные слова и профиль отбирают позиции. Дальше действует сортировка каталога.</dd>
          <dt>M2 · Смысл</dt><dd>Сравнивает запрос с названием по векторам E5.</dd>
          <dt>M3 · Формула</dt><dd>Объединяет смысл, слова, словарь профиля и предпочтения ОКПД2.</dd>
          <dt>M4 · Оценки</dt><dd>Учитывает близость к двум группам проверенных работ.</dd>
          <dt>M5 · CatBoost</dt><dd>Учит порядок по 14 признакам, включая сумму и годы.</dd>
          <dt>M6 · CatBoost с оценками</dt><dd>Добавляет к M5 две близости к группам работ.</dd>
        </dl>
        <p>Как получить отчёт по пяти профилям, описано в docs/catboost.md.</p>
      </section>}
      <section aria-label="Сравнение мест">
        <h2>Сравнение мест</h2>
        <p>Показаны первые десять позиций каждого режима по одному запросу.
          «Не найдено» означает отсутствие в первой десятке. Шкалы методов различаются.
          Один запрос не заменяет проверку качества на независимых данных.</p>
        {data.coverage && <CoverageLine coverage={data.coverage} />}
        {data.effectiveMode && data.versions && <ModelStatus method={data.effectiveMode}
          configured={data.configuredMethod} versions={data.versions}
          profileName={profileName} fallback={data.fallbackReason ?? null} />}
        {data.unavailable.map(m => <p className="notice" key={m}>
          {m === 'M1' ? 'Для сравнения с правилами выберите профиль или задайте обязательные слова.' : m + ' недоступен'}
        </p>)}
        {!items.length ? <p>Нет позиций для сравнения.</p> :
          <div className="comparison-grid" tabIndex={0}>
            <table><thead><tr><th scope="col">Закупка</th>
              {methods.map(m => <th key={m} scope="col">{m}</th>)}</tr></thead>
              <tbody>{items.map(x => <tr key={x.key}>
                <th scope="row">{x.title}<small>{x.key}</small></th>
                {methods.map(m => {
                  const place = data.methods[m].findIndex(y => y.key === x.key) + 1
                  return <td key={m}>{place || 'Не найдено'}</td>
                })}
              </tr>)}</tbody>
            </table>
          </div>}
      </section>
    </>}
  </section>
}
