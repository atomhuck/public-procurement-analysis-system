/**
 * Ручная сетка 24 × 24. Второй контур выделяет смысловую часть знака.
 * Разметку строим исключительно по ключам из этого локального словаря.
 */
const marks = {
  models: ['M3 5H10M14 5H21M3 12H6M10 12H21M3 19H14M18 19H21', 'M10 3V7H14V3ZM6 10V14H10V10ZM14 17V21H18V17Z'],
  catalog: ['M3 5Q3 3 5 3H16L21 8V19Q21 21 19 21H5Q3 21 3 19ZM15 3V9H21M9 12H16M9 16H13', 'M6 12h.2M6 16h.2'],
  customers: ['M3 21H21M5 21V6L14 3V21M14 10L19 8V21M9 10V9M9 14V13M9 21V18', 'M17 13v1m0 3v1'],
  changes: ['M3 7h15l-4-4M21 17H6l4 4M3 7v4M21 13v4', 'M8 11v2m4-3v4m4-3v2'],
  bookmark: ['M5 5Q5 3 7 3H15L19 7V21L12 16L5 21Z', 'M9 8h5'],
  watch: [
    'M8 9C5 12 6 16 9 18M16 9C19 12 18 16 15 18M5 5C0 10 1 17 6 21M19 5C24 10 23 17 18 21',
    'M12 3V6M12 11a2 2 0 1 0 .01 0Z',
  ],
  inbox: ['M3 14 6 4H18L21 14V19Q21 21 19 21H5Q3 21 3 19ZM3 14H8L10 17H14L16 14H21', 'M9 8H15M9 11H13'],
  quarantine: ['M4 3H15L20 8V13M15 3V8H20M8 9H11M8 13H10M4 3V21H11', 'M17 12a4 4 0 1 0 0 8a4 4 0 0 0 0-8M20 19l2 3M17 14v2l1 1'],
  imports: ['M3 13v5q0 3 3 3h12q3 0 3-3v-5M8 16h8', 'M12 2V12M8 8l4 4 4-4'],
  menu: ['M3 6H21M3 12H15M3 18H21', 'M19 11l2 1-2 1Z'],
  search: ['M17 10a7 7 0 1 1-14 0 7 7 0 0 1 14 0ZM15 15l6 6', 'M7 10q0-3 3-3'],
  bell: ['M5 11Q5 5 11 5T17 11V13L20 17H2L5 13ZM9 20q2 2 4 0M11 3V5', 'M17 3Q21 4 21 8'],
  subscribe: ['M4 20V5Q4 3 6 3H14L18 7V10M4 20L10 16L13 18M8 8H13', 'M18 13V21M14 17H22'],
  filters: [
    'M3 6h3m5 0h10M3 17h10m5 0h3',
    'M11 6a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0ZM18 17a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0Z',
  ],
  close: ['M5 5l14 14M5 19 19 5'],
  arrow: ['M3 12H20M14 6l6 6-6 6'],
  chevron: ['M6 10l6 5 6-5'],
  pin: ['M19 10C19 15 12 21 12 21S5 15 5 10a7 7 0 1 1 14 0Z', 'M14 10a2 2 0 1 1-4 0 2 2 0 1 1 4 0Z'],
  date: ['M3 8V7Q3 5 5 5H19Q21 5 21 7V18L18 21H5Q3 21 3 19ZM3 10H21M8 3V7M16 3V7', 'M7 15H11M15 15H17'],
  sort: ['M4 6H15M4 11H12M4 16H8', 'M18 8V20M14 16L18 20 22 16'],
  reset: ['M4 4V10H10M4 10a8 8 0 1 1 1 7'],
  check: ['M4 12l5 5L20 6'],
  group: ['M3 6Q3 4 5 4H10L13 7H20V18Q20 20 18 20H5Q3 20 3 18Z', 'M8 13H15'],
  total: ['M3 7h18v13H3zM6 7V4H18', 'M7 11H11M7 15H15'],
  note: ['M4 3H16L20 7V21H4ZM9 11H15M9 15H13', 'M15 3V8H20'],
  time: ['M21 12a9 9 0 1 1-9-9M12 7V12L16 14', 'M16 3l2 1M20 6l1 2'],
}

export type SymbolName = keyof typeof marks
/** Доступное имя задаёт вызывающая кнопка, SVG скрыт от диктора. */
export function Icon({ name }: { name: SymbolName }) {
  const [base, accent] = marks[name]
  return (
    <svg
      className={'glyph glyph-' + name}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.75"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      <path d={base} />
      {accent && <path className="accent" d={accent} />}
    </svg>
  )
}
