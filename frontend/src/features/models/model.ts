import { api } from '../../api/client'

export type ProfileState = {
  profile: string
  method: string
  revision: number
  candidateId: string | null
  activated: string | null
  positive: number
  negative: number
  priority: number
  deferred: number
}
export type Overview = {
  configured: boolean
  owner: boolean
  expiresAt?: string
  profiles: ProfileState[]
}
export type Dataset = {
  datasetId: string
  cutoff: string
  origin: string
  groups: number
  newDecisions?: number
}
export type Run = {
  runId: string
  datasetId: string
  method: string
  stage: string
  reason: string | null
  progress: Record<string,string>
  createdAt: string
  updatedAt: string
}
export type Version = {
  candidateId: string
  method: string
  origin: string
  cutoff: string
  reportId: string | null
  state: string
  result: string | null
  previous: boolean
}
type Metrics = { ndcg: number; recall: number }
export type Evidence = {
  metrics: Metrics | null
  formula: Metrics | null
  active: Metrics | null
  positive?: number
  negative?: number
  customers?: number
  parity?: boolean
  performance?: { positions: number; attempts: number; withinTwoSeconds: number }
}
export type Details = Overview & { datasets: Dataset[]; runs: Run[]; versions: Version[] }
export type Entry = {
  revision: number
  previousId: string | null
  candidateId: string | null
  action: string
  result: string
  reason: string | null
  recordedAt: string
  actor: string
}
export type Action = 'activate' | 'disable' | 'rollback'
export type Intent = {
  intentId: string
  permission: string
  profile: string
  revision: number
  method: string
  previousId: string | null
  candidateId: string | null
  expiresAt: string
  action: Action
}

export const methods: Record<string,string> = {
  all:'Все методы · M4, M5 и M6',
  M3:'Базовая формула',
  M4:'Центроиды',
  M5:'CatBoost · 14 признаков',
  M6:'CatBoost с центроидами · 16 признаков',
}
export const origins: Record<string,string> = {
  expert:'Экспертная разметка', working:'Рабочие оценки', synthetic:'Учебные данные',
}
export const stages: Record<string,string> = {
  queued:'В очереди', training:'Идёт обучение', validating:'Идёт проверка',
  finished:'Проверка завершена', insufficient:'Недостаточно данных', failed:'Ошибка обучения',
  draft:'Обучена, ожидает проверки', evaluated:'Оценена', not_selected:'Не выбрана для допуска',
  blocked:'Заблокирована', stale:'Проверка устарела', retired:'В архиве', active:'В поиске',
  rejected:'Отклонена', ready:'Проверена, ждёт подтверждения',
}

// Клиент объясняет полученное решение. Допуск вычисляет и перепроверяет сервер.
const reasons: Record<string,string> = {
  independent_test_required:'Нужна независимая экспертная проверка.',
  few_labels:'Добавьте подходящие и неподходящие примеры, затем подготовьте новый срез.',
  timeout:'Время обучения истекло. Проверьте доступность службы.',
  training_failed:'Обучение прервано. Проверьте доступные ресурсы.',
  invalid_output:'Не удалось проверить результат обучения.',
  quality:'Не пройдены пороги качества. Сравните изменения метрик с условиями допуска.',
  quota:'Мало примеров, планов или заказчиков для независимой проверки.',
  performance:'Не пройдена проверка скорости на 100 000 позиций.',
  synthetic:'Учебные данные не допускаются к рабочему поиску.',
  changed:'Изменились условия опыта. Нужна новая проверка.',
  stale:'Версия или условия проверки изменились.',
  reused:'Контрольный набор уже использован.',
  invalid:'Ошибка в протоколе сравнения.',
  incomplete:'Для решения не хватает измерений.',
  provenance:'Нельзя подтвердить независимость проверки.',
  nomination:'Версия не прошла отбор.',
  operations_pending:'Нужно проверить скорость и совпадение порядка.',
  blocked:'Пакет недоступен. Обратитесь к координатору.',
}
export function reason(code: string) {
  return reasons[code] ?? 'Уточните причину в протоколе проверки.'
}

export function command<T>(profile: string, revision: number,
  action: 'runs' | 'intents' | 'confirm' | 'cancel', body: unknown) {
  return api<T>('/models/profiles/' + profile + '/' + action, 'POST', body,
    { 'If-Match': String(revision), 'Idempotency-Key': crypto.randomUUID() })
}
