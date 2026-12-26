import { useEffect, useState, type ReactNode } from 'react'
import { Link, NavLink, useLocation } from 'react-router-dom'
import { Icon } from './Icon'
import mark from '../assets/mark.svg'
import { useApi } from '../api/client'

const menu = [
  ['/', 'catalog', 'Каталог'],
  ['/customers', 'customers', 'Заказчики'],
  ['/changes', 'changes', 'Изменения'],
  ['/favorites', 'bookmark', 'Избранное'],
  ['/subscriptions', 'watch', 'Подписки'],
  ['/notifications', 'inbox', 'Входящие'],
  ['/imports', 'imports', 'Загрузки'],
] as const

/** Оболочка остаётся смонтированной при переходах. Активность карточки наследуется от раздела. */
export function Shell({ children }: { children: ReactNode }) {
  const url = useLocation()
  const [rev, refresh] = useState(0)
  const { data } = useApi<{ unread: number }>('/notifications?unreadOnly=true', rev)
  useEffect(() => {
    const onRead = () => refresh((n) => n + 1)
    window.addEventListener('read', onRead)
    return () => window.removeEventListener('read', onRead)
  }, [])
  useEffect(() => {
    if (url.pathname !== '/' || !document.activeElement?.classList.contains('strong')) window.scrollTo(0, 0)
  }, [url])
  return (
    <div className="layout">
      <a className="skip" href="#main">
        К содержанию
      </a>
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
              {path === '/notifications' && !!data?.unread && <b>{data.unread}</b>}
            </NavLink>
          ))}
        </nav>
        <small>
          Локальное рабочее место
          <br />
          44-ФЗ · Ростовская область
        </small>
      </aside>
      <main id="main" tabIndex={-1}>
        <header>
          <span>Мониторинг планов-графиков</span>
          <span className="region">
            <Icon name="pin" /> Ростовская область · 44-ФЗ
          </span>
          <Link to="/notifications" aria-label="Входящие">
            <Icon name="bell" />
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
