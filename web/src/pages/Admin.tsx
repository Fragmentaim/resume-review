import { useEffect, useState, type FormEvent } from 'react'
import { Search, ShieldCheck, Activity, Gauge, Users } from 'lucide-react'
import { useSearchParams } from 'react-router-dom'
import { Performance } from './Performance'
import { Observations } from './Observations'
import { api, errorText, json } from '../api'
import { Blank, Busy, ErrorNote, Pagination } from '../ui'
import { timestamp, type Result, type User } from '../types'

export function Admin({user}: {user: User}) {
  const [query, change] = useSearchParams()
  const observe = query.get('tab') === 'observations'
  const performance = query.get('tab') === 'performance'
  return <main className="shell admin">
    <nav className="obs-nav">
      <button aria-pressed={!observe && !performance} onClick={() => change({})}><Users size={16}/>用户管理</button>
      <button aria-pressed={observe} onClick={() => change({tab:'observations'})}><Activity size={16}/>运行日志</button>
      <button aria-pressed={performance} onClick={() => change({tab:'performance'})}><Gauge size={16}/>性能监控</button>
    </nav>
    {performance ? <Performance/> : observe ? <Observations/> : <>
    <div className="admin-heading"><div className="admin-mark"><ShieldCheck size={24} /></div><div><h1>用户管理</h1></div></div>
    <Table actor={user} /></>}
  </main>
}

function Table({actor}: {actor: User}) {
  const [input, setInput] = useState('')
  const [status, setStatus] = useState('')
  const [filters, setFilters] = useState({ q: '', status: '' })
  const [page, setPage] = useState(1)
  const [result, setResult] = useState<Result<User>>()
  const [loading, setLoading] = useState(true)
  const [fault, setFault] = useState('')
  const [busy, setBusy] = useState('')
  const [refresh, setRefresh] = useState(0)
  useEffect(() => {
    const controller = new AbortController()
    const query = new URLSearchParams({ page: String(page) })
    Object.entries(filters).forEach(([key, value]) => { if (value) query.set(key, value) })
    setLoading(true)
    setFault('')
    api<Result<User>>('/admin/users?' + query, { signal: controller.signal })
      .then(setResult).catch(err => { if (!controller.signal.aborted) setFault(errorText(err)) })
      .finally(() => { if (!controller.signal.aborted) setLoading(false) })
    return () => controller.abort()
  }, [filters, page, refresh])
  function search(event: FormEvent) {
    event.preventDefault()
    setPage(1)
    setFilters({ q: input.trim(), status })
  }
  async function toggle(user: User) {
    setBusy(user.id)
    setFault('')
    try {
      await api('/admin/users/' + user.id + '/status', json('PATCH', { enabled: !user.enabled }))
      setRefresh(count => count + 1)
    } catch(err) {setFault(errorText(err))}
    finally {setBusy('')}
  }
  return <section className="panel admin-panel">
    <form className="admin-filters" onSubmit={search}>
      <label className="search-input"><Search size={17} /><input aria-label="搜索邮箱" placeholder="搜索邮箱" value={input} onChange={event => setInput(event.target.value)} /></label>
      <label className="select-filter"><span>状态</span><select aria-label="筛选状态" value={status} onChange={event => setStatus(event.target.value)}>
        <option value="">全部</option>
        <option value="enabled">启用</option><option value="disabled">停用</option>
      </select></label>
      <button className="btn btn-primary" type="submit">查询</button>
    </form>
    {fault && <ErrorNote message={fault} />}
    {loading && !result ? <div className="loading-panel"><Busy /></div> : null}
    {!loading && result?.items.length === 0 && <Blank title="没有符合条件的记录" />}
    {!!result?.items.length && <div className="admin-table-scroll" aria-busy={loading}>
      <table><thead><tr><th>邮箱</th><th>角色</th><th>注册时间</th><th>状态</th><th>操作</th></tr></thead><tbody>
        {result.items.map(user => <tr key={user.id}>
          <td className="primary-cell">{user.email}</td><td>{user.role === 'admin' ? '管理员' : '用户'}</td><td>{timestamp(user.createdAt)}</td>
          <td><span className={'chip ' + (user.enabled ? 'status-succeeded' : 'status-interrupted')}>{user.enabled ? '启用' : '停用'}</span></td>
          <td>{user.id === actor.id ? <span className="muted">当前账号</span> : <button className="btn btn-quiet table-btn" type="button" disabled={busy === user.id} onClick={() => void toggle(user)}>{user.enabled ? '停用' : '启用'}</button>}</td>
        </tr>)}
      </tbody></table>
    </div>}
    {!!result && <Pagination page={page} total={result.total} turn={setPage} />}
  </section>
}
