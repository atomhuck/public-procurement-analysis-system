import {useEffect,useState,type ReactNode} from 'react'
import {Link,NavLink,useLocation,useSearchParams} from 'react-router-dom'
import {Bell,Bookmark,Building2,ChartNoAxesCombined,CloudDownload,History,Layers,Radio} from 'lucide-react'
import {useApi} from './api/client'

const menu=[
  ['/',Layers,'Каталог'],['/customers',Building2,'Заказчики'],['/changes',History,'Изменения'],
  ['/favorites',Bookmark,'Избранное'],['/subscriptions',Radio,'Подписки'],
  ['/notifications',Bell,'Входящие'],['/imports',CloudDownload,'Загрузки']
] as const

export function State({error}:{error?:string}) {
  return error?<div role="alert" className="panel">{error} <button onClick={()=>location.reload()}>Повторить</button></div>
    :<p role="status">Загружаем данные…</p>
}

export function Title({children,action}:{children:ReactNode,action?:ReactNode}) {
  return <div className="line"><h1>{children}</h1>{action}</div>
}

export function Pager({page,hasNext}:{page:number,hasNext:boolean}) {
  const [params,set]=useSearchParams()
  function go(p:number){params.set('page',String(p));set(params)}
  if(page===1&&!hasNext)return null
  return <div className="pager"><button disabled={page<=1} onClick={()=>go(page-1)}>Назад</button>
    Страница {page}<button disabled={!hasNext} onClick={()=>go(page+1)}>Далее</button></div>
}

export function Back({fallback='/'}:{fallback?:string}) {
  const {state}=useLocation()
  return <Link className="back" to={state?.from||fallback}>← Вернуться</Link>
}

export default function App(){
  const url=useLocation()
  const [revision,refresh]=useState(0)
  const {data}=useApi<{unread:number}>('/notifications?unreadOnly=true',revision)
  useEffect(()=>{window.scrollTo(0,0);refresh(x=>x+1)},[url])
  useEffect(()=>{
    const update=()=>refresh(x=>x+1)
    window.addEventListener('read',update)
    return ()=>window.removeEventListener('read',update)
  },[])
  return <div className="layout">
    <aside><Link className="brand" to="/"><ChartNoAxesCombined/>Планы закупок</Link>
      <nav aria-label="Разделы">{menu.map(([path,Icon,name])=>
        <NavLink key={path} to={path} end={path==='/'}>
          <Icon size={18}/>{name}{path==='/notifications'&&!!data?.unread&&<b>{data.unread}</b>}
        </NavLink>)}</nav>
      <small>Локальное рабочее место<br/>44-ФЗ · Ростовская область</small></aside>
    <main><header>Мониторинг планов-графиков <span>Регион заказчика · 61</span></header>
      <section id="workspace"><State/></section>
      <footer>Локальная выборка · Время московское · Финансирование по плану. Объявление торгов не проверяется.</footer>
    </main>
  </div>
}
