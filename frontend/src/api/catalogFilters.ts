import type { Filters } from './client'
/** Адрес содержит применённые условия, форма отдельно хранит черновик. */
export const fields: Filters = {
  q: 'Предмет закупки',
  profile: 'Направление',
  year: 'Год позиции',
  customer: 'Название заказчика',
  inn: 'ИНН',
  okpdPrefix: 'ОКПД2',
  planYear: 'Год плана',
  minAmount: 'Сумма от, ₽',
  maxAmount: 'Сумма до, ₽',
  exclude: 'Исключить через ;',
  customerId: 'ID заказчика',
}
export function draftFrom(params: URLSearchParams) {
  return Object.fromEntries([...params].filter(([key]) => Object.hasOwn(fields, key)))
}
