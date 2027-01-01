import { Drawer, useCompact } from './Drawer'
import { useEffect, useState, type ReactNode } from 'react'
import { Link, NavLink, useLocation } from 'react-router-dom'
import { Icon } from './Icon'
// Отдельный SVG разрешён политикой default-src 'self'. Встроенный data: браузер блокирует.
import mark from '../assets/mark.svg?no-inline'
import { useUnread } from '../api/useUnread'

const menu = [
  ['/', 'catalog', 'Каталог'],
  ['/models', 'models', 'Модели'],
  ['/customers', 'customers', 'Заказчики'],
  ['/changes', 'changes', 'Изменения'],
  ['/favorites', 'bookmark', 'Избранное'],
  ['/subscriptions', 'watch', 'Подписки'],
  ['/notifications', 'inbox', 'Входящие'],
  ['/imports', 'imports', 'Загрузки'],
  ['/quarantine', 'quarantine', 'Карантин'],
] as const

/** Оболочка остаётся смонтированной при переходах. Активность карточки наследуется от раздела. */
export function Shell({ children }: { children: ReactNode }) {
  const url = useLocation()
  const unread = useUnread(url.pathname)
  useEffect(() => {
    if (url.pathname !== '/' || !document.activeElement?.classList.contains('strong')) window.scrollTo(0, 0)
  }, [url])
  const compact = useCompact(1023)
  const [opened, open] = useState(false)
  useEffect(() => open(false), [compact, url])
  const navigation = (
    <aside>
      <Link className="brand" to="/">
        <img src={mark} width="40" height="40" alt="" />
        Планы закупок
      </Link>
      <nav aria-label="Разделы">
        {menu.map(([path, key, name]) => (
          <NavLink
            key={path}
            to={path}
            end={path === '/'}
            className={({ isActive }) =>
              isActive || (path === '/' && url.pathname.startsWith('/positions/')) ? 'active' : ''
            }
          >
            <Icon name={key} />
            {name}
            {path === '/notifications' && !!unread && <b>{unread}</b>}
          </NavLink>
        ))}
      </nav>
      <small>
        {import.meta.env.VITE_DATA_LABEL || 'Локальное рабочее место'}
        <br />
        44-ФЗ · Ростовская область
      </small>
    </aside>
  )
  return (
    <div className="layout">
      <a className="skip" href="#main">
        К содержанию
      </a>
      {compact
        ? opened && (
            <Drawer mode="menu" close={() => open(false)}>
              {navigation}
            </Drawer>
          )
        : navigation}
      <main id="main" tabIndex={-1}>
        <header>
          {compact && (
            <button aria-label="Меню" aria-expanded={opened} onClick={() => open(true)}>
              <Icon name="menu" />
            </button>
          )}
          {compact && <img src={mark} width="36" height="36" alt="Планы закупок" />}
          <span className="intro">{import.meta.env.VITE_DATA_LABEL || 'Мониторинг планов-графиков'}</span>
          <span className="region">
            <Icon name="pin" /> Ростовская область · 44-ФЗ
          </span>
          <Link to="/notifications" aria-label="Входящие">
            <Icon name="bell" />
            {compact && !!unread && <b>{unread}</b>}
          </Link>
        </header>
        {children}
        <footer>
          Локальная выборка · Время московское · Финансирование по плану. Объявление торгов не проверяется.
        </footer>
      </main>
    </div>
  )
}
