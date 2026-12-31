import { useApi } from '../../api/client'
import { methods, type Overview } from '../models/model'
import type { Coverage } from './SearchStatus'

export type ModelVersions = {
  scoring: string
  preferences: string
  candidateId?: string | null
  positiveCount?: number
  negativeCount?: number
  profileRevision?: number
}

type Props = {
  method: string
  configured?: string
  profileName?: string
  fallback: string | null
  versions: ModelVersions
}

export function ProfileMethod({ profile }: { profile?: string }) {
  const { data, error } = useApi<Overview>(profile ? '/models/profiles' : '')
  const selected = data?.profiles.find(p => p.profile === profile)
  if (!profile) return <p>Без направления применяется базовая формула M3.</p>
  if (!selected) return error ? <p>Не удалось проверить версию профиля.</p> : null
  return <p>Для нового поиска настроен {selected.method} · {methods[selected.method]}
    {selected.candidateId && ' · Версия ' + selected.candidateId}</p>
}

export function CoverageLine({ coverage }: { coverage: Coverage }) {
  return <div className="caption">В отборе · Доступно {coverage.indexed} из {coverage.eligible}
    {' · '}В очереди {coverage.pending} · Ошибок {coverage.failed}</div>
}

export function ModelStatus({ method, configured, profileName, fallback, versions }: Props) {
  const reasons: Record<string,string> = {
    no_profile: 'Без направления учитываются смысл и слова.',
    no_active_model: 'В этом направлении нет активной обученной модели. Применены базовые веса.',
    insufficient: 'Недостаточно размеченных данных. Применены базовые веса.',
    model_unavailable: 'Обученная версия недоступна. Применены базовые веса.',
  }
  return <section className="caption" aria-label="Метод ранжирования">
    <strong>{profileName || 'Без направления'} · Применён {method} · {methods[method]}</strong>
    {configured && configured !== method && <div>Настроен {configured}. Этот запрос выполнен с заменой метода.</div>}
    {fallback && <span>{reasons[fallback] ?? 'Для этого запроса применена базовая формула.'}</span>}
    {versions.candidateId && <div>Версия {versions.candidateId}</div>}
    {method === 'M4' && <p>Метод центроидов · Подходящих примеров {versions.positiveCount}
      {' · '}Неподходящих {versions.negativeCount}</p>}
    <div>{versions.scoring} · {versions.preferences} · Ревизия направления {versions.profileRevision ?? 0}</div>
  </section>
}

export function boosted(method?: string) {
  return method === 'M5' || method === 'M6'
}

// Порядок полей фиксирует BenchmarkService.columns. Сумму берём из позиции без потери точности.
export function BoostFeatures({ values, method }: { values?: (number|string)[]; method: string }) {
  if (!values || values.length !== (method === 'M6' ? 16 : 14)) return <p>Нет данных о признаках.</p>
  const value = (index: number) => Number(values[index]).toLocaleString('ru-RU',{ maximumFractionDigits:4 })
  const code = values[13]
  return <div>
    <p>Смысловая близость · {value(0)}</p>
    <p>Доля совпавших слов · {values[4] ? value(1) : 'не применяется'}</p>
    <p>Словарь профиля · {values[5] ? (values[2] ? 'совпал' : 'не совпал') : 'не применяется'}</p>
    <p>Предпочтительный код · {values[6] ? (values[3] ? 'совпал' : 'не совпал') : 'не применяется'}</p>
    <p>Группа ОКПД2 · {code === '__MISSING__' ? 'не указана' : code === '__MULTIPLE__' ? 'несколько групп' : code}</p>
    <p>{values[8] ? 'Сумма отсутствует' : 'Сумма указана'}
      {' · '}Год плана {values[10] ? 'отсутствует' : values[9]}
      {' · '}Год позиции {values[12] ? 'отсутствует' : values[11]}</p>
    {method === 'M6' && <p>Сходство с подходящими примерами · {value(14)}
      {' · '}С неподходящими · {value(15)}</p>}
    <p>Значения признаков не показывают вклад каждого из них в место закупки.</p>
  </div>
}
