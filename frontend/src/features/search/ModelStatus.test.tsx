import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, expect, test, vi } from 'vitest'
import { BoostFeatures, ModelStatus, ProfileMethod } from './ModelStatus'
import { ComparisonPanel } from './ComparisonPanel'

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

test('состояние одной темы не переносится на другую', () => {
  const versions = { scoring: 'hybrid-1', preferences: 'synthetic-1' }
  const { rerender } = render(<ModelStatus method="M4" fallback={null} versions={{
    ...versions, candidateId: 'approved', profileRevision: 3, positiveCount: 31, negativeCount: 35,
  }} />)
  expect(screen.getByText(/Подходящих примеров 31/)).toBeTruthy()
  rerender(<ModelStatus method="M3" fallback="insufficient" versions={versions} />)
  expect(screen.queryByText(/approved/)).toBeNull()
  expect(screen.getByText(/Недостаточно размеченных/)).toBeTruthy()
  rerender(<ModelStatus method="M3" fallback="model_unavailable" versions={versions} />)
  expect(screen.getByText(/Обученная версия недоступна/)).toBeTruthy()
})

test('пропуски, несколько групп ОКПД2, отсутствие признака и ноль различаются', () => {
  const {rerender} = render(<BoostFeatures method="M6" />)
  expect(screen.getByText('Нет данных о признаках.')).toBeTruthy()
  rerender(<BoostFeatures method="M5" values={[0,0,0,0,0,0,0,0,0,0,1,2027,0,'__MISSING__']} />)
  expect(screen.getByText(/Сумма указана.*отсутствует.*2027/)).toBeTruthy()
  expect(screen.getByText(/Группа ОКПД2 · не указана/)).toBeTruthy()
  expect(screen.getAllByText(/не применяется/)).toHaveLength(3)
  rerender(<BoostFeatures method="M5" values={[.7,0,0,0,1,1,1,0,0,2026,0,2027,0,'__MULTIPLE__']} />)
  expect(screen.getAllByText(/не совпал/)).toHaveLength(2)
  expect(screen.getByText(/Группа ОКПД2 · несколько групп/)).toBeTruthy()
})

test('настройка профиля доступна до нового поиска', async () => {
  vi.stubGlobal('fetch', vi.fn(async () => Response.json({profiles:[
    {profile:'schemes', method:'M6', candidateId:'v6'}, {profile:'geo', method:'M3', candidateId:null},
  ]})))
  const {rerender} = render(<ProfileMethod profile="schemes" />)
  await screen.findByText(/Версия v6/)
  rerender(<ProfileMethod profile="geo" />)
  expect(screen.getByText(/настроен M3/)).toBeTruthy()
  expect(screen.queryByText(/Версия v6/)).toBeNull()
})

test('сравнение показывает охват и результат, полученный в том же ответе, исключает дубли M3', () => {
  const data = {
    methods:{M3:[]}, unavailable:['M6'], coverage:{indexed:2,eligible:6,pending:3,failed:1},
    configuredMethod:'M6', effectiveMode:'M3', versions:{scoring:'hybrid-1',preferences:'synthetic-1'},
    fallbackReason:'model_unavailable',
  }
  const {rerender} = render(<ComparisonPanel profileName="Схемы" data={data} close={vi.fn()} />)
  expect(screen.getByText(/Схемы · Применён M3/)).toBeTruthy()
  expect(screen.getByText(/Доступно 2 из 6/)).toBeTruthy()
  expect(screen.getByText('M6 недоступен')).toBeTruthy()
  rerender(<ComparisonPanel profileName="Схемы" data={{...data,unavailable:[],effectiveMode:'M6',
    versions:{...data.versions,candidateId:'new-version'}, fallbackReason:undefined}} close={vi.fn()} />)
  expect(screen.getByText(/Версия new-version/)).toBeTruthy()
})
