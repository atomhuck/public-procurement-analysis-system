export type ModelVersions = {
  scoring: string
  preferences: string
  candidateId?: string
  positiveCount?: number
  negativeCount?: number
  profileRevision?: number
}

type Props = { method: string; fallback: string | null; versions: ModelVersions }

export function ModelStatus({ method, fallback, versions }: Props) {
  const reasons: Record<string,string> = {
    no_profile: 'Без направления учитываются смысл и слова.',
    no_active_model: 'В этом направлении нет активной обученной модели. Применены базовые веса.',
    insufficient: 'Недостаточно размеченных данных. Применены базовые веса.',
    model_unavailable: 'Обученная версия недоступна. Применены базовые веса.',
  }
  return <section className="caption" aria-label="Метод ранжирования">
    {fallback && <span>{reasons[fallback]}</span>}
    {method === 'M4' && <p>Метод центроидов · Версия {versions.candidateId}
      {' · '}Подходящих примеров {versions.positiveCount} · Неподходящих {versions.negativeCount}</p>}
    <div>{versions.scoring} · {versions.preferences} · Ревизия направления {versions.profileRevision ?? 0}</div>
  </section>
}
