import { useRef, type CSSProperties } from 'react'
import { FileText, LogOut, ShieldCheck, UserRound, X } from 'lucide-react'
import { Link, useMatch } from 'react-router-dom'
import type { User } from './types'

export function MobileDock({user, logout}: {user: User; logout: () => Promise<void>}) {
  const account = useRef<HTMLDialogElement>(null)
  const documentRoute = useMatch('/documents/:id')
  const homeRoute = useMatch('/')
  const adminRoute = useMatch('/admin')
  const library = Boolean(homeRoute || documentRoute)
  const isAdmin = user.role === 'admin'
  const selected = isAdmin && adminRoute ? 1 : 0
  const indicators = { '--dock-count': isAdmin ? 3 : 2, '--dock-selected': selected } as CSSProperties
  return <>
    <nav className="mobile-dock" aria-label="底部导航" style={indicators}>
      <span className="dock-indicator" aria-hidden="true" />
      <Link to="/" aria-current={library ? 'page' : undefined} className={library ? 'dock-tab current' : 'dock-tab'}><FileText size={19} />简历</Link>
      {isAdmin && <Link to="/admin" aria-current={adminRoute ? 'page' : undefined} className={adminRoute ? 'dock-tab current' : 'dock-tab'}><ShieldCheck size={19} />管理</Link>}
      <button className="dock-tab" type="button" onClick={() => account.current?.showModal()} aria-haspopup="dialog"><UserRound size={19} />我的</button>
    </nav>
    <dialog className="account-sheet" ref={account} aria-labelledby="account-sheet-title">
      <div className="account-sheet-body">
        <header><h2 id="account-sheet-title">我的账号</h2><button type="button" className="icon-btn" onClick={() => account.current?.close()} aria-label="关闭账号"><X size={19} /></button></header>
        <p><span className="avatar">{user.email[0].toUpperCase()}</span><strong>{user.email}</strong></p>
        <button className="btn btn-quiet" type="button" onClick={() => { account.current?.close(); void logout() }}><LogOut size={17} />退出登录</button>
      </div>
    </dialog>
  </>
}
