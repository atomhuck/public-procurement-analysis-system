/** Ранг p95 по ближайшему большему порядковому номеру. Прогрев не включаем. */
export function measure(samplesMs: number[]) {
  if (samplesMs.length !== 20 || samplesMs.some((x) => x < 0 || !Number.isFinite(x)))
    throw Error('Нужны 20 измерений')
  const sorted = [...samplesMs].sort((a, b) => a - b)
  return { samplesMs, p50Ms: sorted[9], p95Ms: sorted[18], maxMs: sorted[19] }
}
