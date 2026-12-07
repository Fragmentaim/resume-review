import { useEffect, useState, type FormEvent } from 'react'
import { Activity, Search, ShieldCheck, UsersRound } from 'lucide-react'
import { useSearchParams } from 'react-router-dom'
import { api, errorText, json } from '../api'
import { Blank, Busy, ErrorNote, Pagination } from '../ui'
import { roleLabel, timestamp, type Call, type Result, type User } from '../types'

type Tab = 'users' | 'calls'
type Filters = { q: string; status: string; agent: string }

const callStatus = { running: '运行中', succeeded: '成功', failed: '失败' }

export function Admin({user}: {user: User}) {
  const [query, setQuery] = useSearchParams()
  const tab: Tab = query.get('tab') === 'calls' ? 'calls' : 'users'
  return <main className="shell admin">
    <div className="admin-heading"><div className="admin-mark"><ShieldCheck size={24} /></div><div><h1>管理后台</h1><p>管理用户账号，查看模型调用状态和失败原因。</p></div></div>
    <div className="admin-tabs" aria-label="管理功能">
      <button type="button" aria-pressed={tab === 'users'} className={tab === 'users' ? 'is-active' : ''} onClick={() => setQuery({})}><UsersRound size={17} />用户管理</button>
      <button type="button" aria-pressed={tab === 'calls'} className={tab === 'calls' ? 'is-active' : ''} onClick={() => setQuery({ tab: 'calls' })}><Activity size={18} />模型调用</button>
    </div>
    <Table key={tab} tab={tab} actor={user} />
  </main>
}

function Table({tab, actor}: {tab: Tab; actor: User}) {
  const [input, setInput] = useState('')
  const [status, setStatus] = useState('')
  const [agent, setAgent] = useState('')
  const [filters, setFilters] = useState<Filters>({ q: '', status: '', agent: '' })
  const [page, setPage] = useState(1)
  const [result, setResult] = useState<Result<User | Call>>()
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
    api<Result<User | Call>>('/admin/' + (tab === 'users' ? 'users' : 'model-calls') + '?' + query, { signal: controller.signal })
      .then(setResult).catch(err => { if (!controller.signal.aborted) setFault(errorText(err)) })
      .finally(() => { if (!controller.signal.aborted) setLoading(false) })
    return () => controller.abort()
  }, [tab, filters, page, refresh])
  function search(event: FormEvent) {
    event.preventDefault()
    setPage(1)
    setFilters({ q: input.trim(), status, agent })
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
      <label className="search-input"><Search size={17} /><input aria-label={tab === 'users' ? '搜索邮箱' : '搜索模型'} placeholder={tab === 'users' ? '搜索邮箱' : '搜索模型'} value={input} onChange={event => setInput(event.target.value)} /></label>
      {tab === 'calls' && <label className="select-filter"><span>角色</span><select aria-label="调用角色" value={agent} onChange={event => setAgent(event.target.value)}>
        <option value="">全部</option>{Object.entries(roleLabel).map(([id, title]) => <option key={id} value={id}>{title}</option>)}
      </select></label>}
      <label className="select-filter"><span>状态</span><select aria-label="筛选状态" value={status} onChange={event => setStatus(event.target.value)}>
        <option value="">全部</option>
        {tab === 'users' ? <><option value="enabled">启用</option><option value="disabled">停用</option></> : Object.entries(callStatus).map(([id, label]) => <option value={id} key={id}>{label}</option>)}
      </select></label>
      <button className="btn btn-primary" type="submit">查询</button>
    </form>
    {fault && <ErrorNote message={fault} />}
    {loading && !result ? <div className="loading-panel"><Busy /></div> : null}
    {!loading && result?.items.length === 0 && <Blank title="没有符合条件的记录" />}
    {!!result?.items.length && <div className="admin-table-scroll" aria-busy={loading}>
      {tab === 'users' ? <table><thead><tr><th>邮箱</th><th>角色</th><th>注册时间</th><th>状态</th><th>操作</th></tr></thead><tbody>
        {(result.items as User[]).map(user => <tr key={user.id}>
          <td className="primary-cell">{user.email}</td><td>{user.role === 'admin' ? '管理员' : '用户'}</td><td>{timestamp(user.createdAt)}</td>
          <td><span className={'chip ' + (user.enabled ? 'status-succeeded' : 'status-interrupted')}>{user.enabled ? '启用' : '停用'}</span></td>
          <td>{user.id === actor.id ? <span className="muted">当前账号</span> : <button className="btn btn-quiet table-btn" type="button" disabled={busy === user.id} onClick={() => void toggle(user)}>{user.enabled ? '停用' : '启用'}</button>}</td>
        </tr>)}
      </tbody></table> : <table><thead><tr><th>模型 / 任务</th><th>角色</th><th>调用时间</th><th>耗时</th><th>状态</th><th>失败原因</th></tr></thead><tbody>
        {(result.items as Call[]).map(call => <tr key={call.id}>
          <td className="primary-cell">{call.model}<small title={call.runId}>{call.runId.slice(0, 8)}</small></td>
          <td>{roleLabel[call.agent]}</td><td>{timestamp(call.startedAt)}</td>
          <td>{call.status === 'running' ? '—' : call.latencyMs < 1000 ? call.latencyMs + ' ms' : (call.latencyMs / 1000).toFixed(1) + ' s'}</td>
          <td><span className={'chip status-' + call.status}>{callStatus[call.status]}</span></td>
          <td className="call-error">{call.errorMessage ? <>{call.errorMessage}{call.errorCode && <small>{call.errorCode}</small>}</> : '—'}</td>
        </tr>)}
      </tbody></table>}
    </div>}
    {!!result && <Pagination page={page} total={result.total} turn={setPage} />}
  </section>
}
