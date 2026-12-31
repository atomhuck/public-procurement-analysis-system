import type { ReactNode } from 'react'
import { Shell } from './components/Shell'
export { State } from './components/States'
export { Pager } from './components/Pager'
import './style.css'
import './styles/catalog.css'
import './styles/responsive.css'
import Catalog from './pages/Catalog'
import Customer, { Customers } from './pages/Customer'
import Position from './pages/Position'
import Changes, { ChangeCard } from './pages/Changes'
import Favorites from './pages/Favorites'
import Subscriptions from './pages/Subscriptions'
import Notifications, { MessageCard } from './pages/Notifications'
import Quarantine from './pages/Quarantine'
import Imports, { ImportCard } from './pages/Imports'
import ModelsPage from './features/models/ModelsPage'

import { Routes, Route, Link, useLocation, useNavigate } from 'react-router-dom'
export function Title({ children, action }: { children: ReactNode; action?: ReactNode }) {
  return (
    <div className="line">
      <h1>{children}</h1>
      {action}
    </div>
  )
}

export function Back({ fallback = '/' }: { fallback?: string }) {
  const { state } = useLocation()
  const navigate = useNavigate()
  return (
    <Link
      className="back"
      onClick={(e) => {
        if (state?.from && history.state?.idx > 0 && !e.metaKey && !e.ctrlKey && !e.shiftKey && !e.altKey) {
          e.preventDefault()
          navigate(-1)
        }
      }}
      to={state?.from || fallback}
    >
      ← Вернуться
    </Link>
  )
}

export default function App() {
  return (
    <Shell>
      <Routes>
        <Route path="/" element={<Catalog />} />
        <Route path="/models" element={<ModelsPage />} />
        <Route path="/customers" element={<Customers />} />
        <Route path="/customers/:id" element={<Customer />} />
        <Route path="/positions/:id" element={<Position />} />
        <Route path="/changes" element={<Changes />} />
        <Route path="/changes/:id" element={<ChangeCard />} />
        <Route path="/favorites" element={<Favorites />} />
        <Route path="/subscriptions" element={<Subscriptions />} />
        <Route path="/notifications" element={<Notifications />} />
        <Route path="/notifications/:id" element={<MessageCard />} />
        <Route path="/quarantine" element={<Quarantine />} />
        <Route path="/imports" element={<Imports />} />
        <Route path="/imports/:id" element={<ImportCard />} />
        <Route path="*" element={<p>Страница не найдена</p>} />
      </Routes>
    </Shell>
  )
}
