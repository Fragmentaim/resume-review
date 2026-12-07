import { AlertCircle, ArrowUpRight, Check, ChevronLeft, ChevronRight, FileCheck2, FileText, LoaderCircle } from 'lucide-react'
import type { ReactNode } from 'react'
import { Link } from 'react-router-dom'
import type { Status } from './types'
import { statusLabel } from './types'

export function Brand() {
  return <Link className="brand" to="/" aria-label="简评首页">
    <span className="brand-mark"><FileCheck2 size={22} strokeWidth={1.8} /></span><span>简评</span>
  </Link>
}
export function Busy({label = '加载中'}: {label?: string}) {
  return <span className="busy" role="status"><LoaderCircle className="spin" size={16} />{label}</span>
}
export function ErrorNote({message}: {message: string}) {
  return <div className="error-note" role="alert"><AlertCircle size={17} /><span>{message}</span></div>
}
export function Blank({title, children, action}: {title: string; children?: ReactNode; action?: ReactNode}) {
  return <div className="blank"><span className="blank-icon"><FileText size={22} strokeWidth={1.5} /></span>
    <h3>{title}</h3>{children && <p>{children}</p>}{action}
  </div>
}
export function StatusChip({status}: {status: Status}) {
  return <span className={'chip status-' + status}>{status === 'succeeded' && <Check size={12} />}{statusLabel[status]}</span>
}
export function Pagination({page, total, turn}: {page: number; total: number; turn: (page: number) => void}) {
  const pages = Math.max(1, Math.ceil(total / 20))
  return <div className="pagination"><span>共 {total} 条</span><div>
    <button className="icon-btn" type="button" aria-label="上一页" onClick={() => turn(page - 1)} disabled={page <= 1}><ChevronLeft size={17} /></button>
    <span>{page} / {pages}</span>
    <button className="icon-btn" type="button" aria-label="下一页" onClick={() => turn(page + 1)} disabled={page >= pages}><ChevronRight size={17} /></button>
  </div></div>
}
export function OpenPDF({href}: {href: string}) {
  return <a href={href} target="_blank" rel="noreferrer" className="btn btn-quiet"><ArrowUpRight size={16} />在新标签页打开</a>
}
