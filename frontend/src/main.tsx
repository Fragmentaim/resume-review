import { lazy, Suspense, useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, Link, NavLink, Navigate, Route, Routes, useMatch } from 'react-router-dom'
import { ChevronDown, LayoutGrid, LogOut, ShieldCheck } from 'lucide-react'
import '@fontsource-variable/inter'
import './styles.css'
import { api, errorText, RequestError } from './api'
import { Auth } from './pages/Auth'
import { MobileDock } from './MobileDock'
import { Home } from './pages/Home'
import { Admin } from './pages/Admin'
import { Brand, Busy, ErrorNote } from './ui'
import type { User } from './types'

const Workspace = lazy(() => import('./pages/Workspace').then(m => ({default:m.Workspace})))

function App() {
  const privateAccess = ['localhost', '127.0.0.1', '[::1]'].includes(location.hostname)
  const documentRoute = useMatch('/documents/:id')
  const [user, setUser] = useState<User | null>(null)
  const [loading, setLoading] = useState(true)
  const [fault, setFault] = useState('')
  function load() {
    setLoading(true)
    setFault('')
    api<User>('/auth/me').then(setUser).catch((err: unknown) => {
      if (err instanceof RequestError && err.status === 401) setUser(null)
      else setFault(errorText(err))
    }).finally(() => setLoading(false))
  }
  useEffect(load, [])
  async function logout() {
    try {
      await api('/auth/logout', { method: 'POST' })
      setUser(null)
    } catch (err) {
      setFault(errorText(err))
    }
  }
  if (loading) return <main className="boot"><Busy label="正在打开简评" /></main>
  if (fault && !user) return <main className="boot"><ErrorNote message={fault} /><button className="btn btn-primary" onClick={load}>重试</button></main>
  const filing = !privateAccess && <footer className="filing"><a href="https://beian.miit.gov.cn/" target="_blank" rel="noopener">粤ICP备2026198530号-2</a></footer>
  if (!user) return <><Auth onUser={setUser} />{filing}</>
  const admin = privateAccess && user.role === 'admin'
  return <>
    {!documentRoute && <header className="topbar">
      <div className="topbar-inner">
        <Brand />
        {admin && <nav aria-label="主导航">
          <NavLink to="/"><LayoutGrid size={17} />我的简历</NavLink>
          <NavLink to="/admin"><ShieldCheck size={17} />管理后台</NavLink>
        </nav>}
        <details className="account-menu">
          <summary aria-label="账号菜单"><span className="avatar">{user.email[0].toUpperCase()}</span><span className="account-email">{user.email}</span><ChevronDown size={15} /></summary>
          <div className="menu-pop"><span>{user.email}</span><button className="btn btn-quiet" type="button" onClick={logout}><LogOut size={16} />退出登录</button></div>
        </details>
      </div>
    </header>}
    {fault && <div className="shell"><ErrorNote message={fault} /></div>}
    <Routes>
      <Route path="/" element={<Home key={user.id} />} />
      <Route path="/documents/:id" element={<Suspense fallback={<Busy label="正在打开工作台"/>}><Workspace /></Suspense>} />
      <Route path="/admin" element={admin ? <Admin user={user} /> : <Navigate to="/" replace />} />
      <Route path="*" element={<main className="shell missing"><h1>找不到此页面</h1><Link className="btn btn-primary" to="/">返回我的简历</Link></main>} />
    </Routes>
    {!documentRoute && filing}
    <MobileDock user={user} isAdmin={admin} logout={logout} />
  </>
}

createRoot(document.getElementById('root')!).render(<BrowserRouter><App /></BrowserRouter>)
