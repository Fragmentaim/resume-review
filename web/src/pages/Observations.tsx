import { useEffect, useState } from 'react'
import {
  Activity,
  ArrowLeft,
  ChevronRight,
  Clock3,
  Cpu,
  Layers3,
  RefreshCw,
  Search,
  Timer,
  X,
  Zap,
} from 'lucide-react'
import { Avatar } from '../Avatar'
import { api, errorText } from '../api'
import { roleLabel, type Role } from '../types'
import { Busy, ErrorNote } from '../ui'
import './observations.css'

type Entry = {
  id: string
  name: string
  role: Role
  start: number
  duration: number
  model?: string
  payload?: Payload
  summaryOnly?: boolean
  ttft?: number
  input?: number
  output?: number
  cached?: number
  error?: string
}
type Run = {
  version?: string
  session?: string
  call?: string
  tool?: string
  id: string
  kind: string
  trace: string
  start: number
  duration: number
  failed: boolean
  entries: Entry[] | null
}
type Payload = { input: unknown; output: unknown; callId?: string }
const time = (n: number) => new Date(n).toLocaleString('sv-SE').slice(5)
const ms = (n: number) => (n >= 1000 ? (n / 1000).toFixed(2) + ' s' : n.toFixed(n < 10 ? 2 : 0) + ' ms')
const fmt = (n: number) => n.toLocaleString('en-US')
const sum = (calls: Entry[], key: 'input' | 'output' | 'cached') =>
  calls.reduce((s, c) => s + (c[key] ?? 0), 0)
const usage = (calls: Entry[]) => sum(calls, 'input') + sum(calls, 'output')
const roles = Object.keys(roleLabel) as Role[]
const kind = (run: Run) => run.kind === 'application' ? '服务异常' : run.kind === 'runtime' ? '运行事件' : run.kind === 'model' ? '模型请求' : '业务工具'
const status = (run: Run) => run.failed ? '失败' : run.kind === 'runtime' ? '已记录' : '成功'
const tools: Record<string, string> = {
  SessionStart: '会话开始', SessionEnd: '会话结束', ActorStop: '成员停止', ProcessExit: '进程退出',
  PreToolUse: '调用前', PostToolUse: '调用后', PostToolUseFailure: '工具失败',
  view_resume: '查看简历', get_ocr_blocks: '读取段落', add_annotation: '添加批注',
  list_annotations: '查看批注', show_job_match: '岗位匹配', read_draft: '读取草稿',
  write_draft: '修改草稿', render_draft: '渲染候选稿', submit_draft: '交付候选稿',
}
const label = (e: Entry) => e.model || tools[e.name] || e.name

function Stats({ runs }: { runs: Run[] }) {
  const durations = runs.map((r) => r.duration).sort((a, b) => a - b)
  const calls = runs.flatMap((r) => r.entries ?? []).filter((e) => e.model)
  const input = sum(calls, 'input')
  const failed = runs.filter((r) => r.failed).length
  const samples = calls.filter((e) => e.ttft !== undefined)
  const cards = [
    { icon: Layers3, title: '调用总数', value: fmt(runs.length), hint: failed + ' 次失败' },
    {
      icon: Activity,
      title: '成功率',
      value: ((1 - failed / runs.length) * 100).toFixed(1) + '%',
      hint: fmt(calls.length) + ' 次模型请求',
    },
    {
      icon: Clock3,
      title: '平均耗时',
      value: ms(durations.reduce((a, b) => a + b, 0) / runs.length),
      hint: 'P95  ' + ms(durations[Math.ceil(runs.length * 0.95) - 1]),
    },
    {
      icon: Timer,
      title: '平均首段内容耗时',
      value: samples.length ? ms(samples.reduce((s, e) => s + e.ttft!, 0) / samples.length) : '—',
      hint: '首段内容 · ' + samples.length + ' 次采样',
    },
    {
      icon: Cpu,
      title: 'Token 用量',
      value: fmt(usage(calls)),
      hint: '输入缓存命中 ' + (input ? ((100 * sum(calls, 'cached')) / input).toFixed(1) + '%' : '—'),
    },
  ]
  const rows = roles
    .map((role) => {
      const values = runs
        .map((r) => r.entries?.filter((e) => e.role === role) ?? [])
        .filter((group) => group.length)
      return {
        role,
        n: values.length,
        avg:
          values.reduce((s, g) => s + Math.max(...g.map((e) => e.start + e.duration)) - g[0].start, 0) /
          values.length,
      }
    })
    .filter((r) => r.n)
  const bins = Array.from({ length: 7 }, (_, i) => {
    const d = new Date()
    d.setDate(d.getDate() - 6 + i)
    const day = d.toDateString()
    return {
      day: d.getMonth() + 1 + '/' + d.getDate(),
      n: runs.filter((r) => new Date(r.start).toDateString() === day).length,
    }
  })
  return (
    <>
      <div className="obs-stats">
        {cards.map(({ title, icon: Icon, value, hint }) => (
          <article key={title}>
            <span>
              <Icon size={15} />
              {title}
            </span>
            <strong>{value}</strong>
            <small>{hint}</small>
          </article>
        ))}
      </div>
      <div className="obs-panels">
        <section>
          <h3>
            调用趋势 <small>近 7 个自然日</small>
          </h3>
          <div className="obs-chart">
            {bins.map((b) => (
              <div key={b.day}>
                <b>{b.n}</b>
                <i style={{ height: Math.max(2, (77 * b.n) / Math.max(1, ...bins.map((j) => j.n))) }} />
                <small>{b.day}</small>
              </div>
            ))}
          </div>
        </section>
        <section>
          <h3>
            成员耗时 <small>单次调用平均值</small>
          </h3>
          {rows.map((r) => (
            <div key={r.role} className={'obs-bar ' + r.role}>
              <span>{roleLabel[r.role]}</span>
              <div>
                <i style={{ width: (100 * r.avg) / Math.max(1, ...rows.map((x) => x.avg)) + '%' }} />
              </div>
              <b>{ms(r.avg)}</b>
            </div>
          ))}
          {!rows.length && <p className="muted">暂无调用记录</p>}
        </section>
      </div>
    </>
  )
}

function expandArguments(key: string, value: unknown) {
  if (key !== 'arguments' || typeof value !== 'string') return value
  try {
    return JSON.parse(value)
  } catch {
    return value
  }
}

function LogText({ text }: { text: string }) {
  if (text.length <= 4096) return <pre>{text}</pre>
  return <pre>{text.match(/.{1,4096}/gsu)?.map((chunk, i) => <span key={i}>{chunk}</span>)}</pre>
}

function JsonBlock({ data }: { data: unknown }) {
  if (Array.isArray(data) && data.every(v => typeof v === 'string')) {
    return <LogText text={data.join('\n\n') || '没有文本内容'} />
  }
  if (typeof data === 'string') {
    try {
      data = JSON.parse(data)
    } catch {
      return <LogText text={String(data)} />
    }
  }
  if (!data || typeof data !== 'object') return <LogText text={JSON.stringify(data)} />
  return (
    <>
      {Object.entries(data).map(([key, value]) => (
        <details key={key} open={Boolean(value) && ['content', 'messages', 'tool_calls', 'arguments'].includes(key)}>
          <summary>
            {key} {Array.isArray(value) && ' · ' + value.length}
          </summary>
          <LogText text={typeof value === 'string' ? value : JSON.stringify(value, expandArguments, 2)} />
        </details>
      ))}
    </>
  )
}

function Inspector({ run, entry, close }: { run: Run; entry: Entry; close: () => void }) {
  const [payload, setPayload] = useState<Payload | undefined>(entry.payload)
  const [fault, setFault] = useState('')
  const [tab, setTab] = useState<'input' | 'output'>(['runtime', 'application'].includes(run.kind) ? 'output' : 'input')
  useEffect(() => {
    if (entry.summaryOnly || entry.payload) return
    const ctrl = new AbortController()
    api<Payload>('/admin/observations/' + run.id + '/' + entry.id, { signal: ctrl.signal })
      .then(setPayload)
      .catch((e) => {
        if (!ctrl.signal.aborted) setFault(errorText(e))
      })
    return () => ctrl.abort()
  }, [run.id, entry.id, entry.summaryOnly, entry.payload])
  return (
    <aside className="obs-inspect">
      <div className="obs-head">
        <h3>{label(entry)}</h3>
        <button aria-label="关闭详情" onClick={close}>
          <X size={17} />
        </button>
      </div>
      {entry.id && <code>Span {entry.id}</code>}
      <div className="obs-meta">
        <span>
          耗时 <b>{ms(entry.duration)}</b>
        </span>
        {entry.model && (
          <>
            <span>
              首段内容 <b>{entry.ttft ? ms(entry.ttft) : '—'}</b>
            </span>
            <span>
              输入 <b>{fmt(entry.input ?? 0)}</b>
            </span>
            <span>
              输出 <b>{fmt(entry.output ?? 0)}</b>
            </span>
            <span>
              缓存 <b>{fmt(entry.cached ?? 0)}</b>
            </span>
          </>
        )}
      </div>
      {entry.error && <ErrorNote message={entry.error} />}
      {!entry.summaryOnly && <nav className="obs-nav">
        {(['input', 'output'] as const).map((t) => (
          <button key={t} aria-pressed={tab === t} onClick={() => setTab(t)}>
            {run.kind === 'application' ? (t === 'input' ? '来源' : '异常详情') : t === 'input' ? '输入' : '输出'}
          </button>
        ))}
      </nav>}
      {entry.summaryOnly ? <p>本次仅记录执行信息</p> : fault ? (
        <ErrorNote message={fault} />
      ) : payload ? (
        <div className="obs-json">
          {payload[tab] === undefined ? <p>暂无正文</p> : <JsonBlock data={payload[tab]} />}
        </div>
      ) : (
        <Busy />
      )}
    </aside>
  )
}

function Trace({ run, back }: { run: Run; back: () => void }) {
  const entries = run.entries ?? []
  const [entry, select] = useState<Entry | undefined>(entries[0])
  if (run.kind === 'application' && entry) return (
    <section>
      <button className="btn btn-quiet" onClick={back}><ArrowLeft size={15} />运行概览</button>
      <h2>服务异常 <small>{time(run.start)}</small></h2>
      <Inspector run={run} entry={entry} close={back} />
    </section>
  )
  const width = Math.max(1, run.duration, ...entries.map((e) => e.start - run.start + e.duration))
  return (
    <>
      <button className="btn btn-quiet" onClick={back}>
        <ArrowLeft size={15} />
        运行概览
      </button>
      <div className="obs-head">
        <h1>
          {kind(run)} <small>{time(run.start)}</small>
        </h1>
        <span className={'obs-state ' + (run.failed ? 'bad' : '')}>{status(run)}</span>
      </div>
      <details className="obs-ids"><summary>追踪标识</summary><div className="obs-info">
        <code>Trace {run.trace}</code>
        <code>Run {run.id}</code>
        {run.version && <code>版本 · {run.version}</code>}
        {run.session && <code>会话 · {run.session}</code>}
        {run.call && <code>工具调用 · {run.call}</code>}
        <b>{ms(run.duration)}</b>
        <b>{fmt(usage(entries))} tokens</b>
      </div></details>
      <div className={'obs-split' + (entry ? ' selected' : '')}>
        <section className="obs-trace">
          <h3>
            {run.kind === 'runtime' ? '事件上报' : '调用链'} <small>{entries.length} 次调用 · 点击查看输入输出</small>
          </h3>
          <div className="obs-row obs-axis">
            <span>智能体 / 操作</span>
            <div>
              {[0, 0.25, 0.5, 0.75, 1].map((t) => (
                <small key={t}>{ms(width * t)}</small>
              ))}
            </div>
            <span>耗时</span>
          </div>
          {roles.map((role) => {
            const group = entries.filter((e) => e.role === role)
            if (!group.length) return null
            const first = group[0].start,
              span = Math.max(...group.map((e) => e.start + e.duration)) - first
            const bar = (start: number, duration: number) => (
              <div className="obs-track">
                <i
                  style={{
                    marginLeft: (100 * (start - run.start)) / width + '%',
                    width: (100 * duration) / width + '%',
                  }}
                />
              </div>
            )
            return (
              <div key={role} className={'obs-lane ' + role}>
                <div className="obs-row obs-role">
                  <b>{roleLabel[role]}</b>
                  {bar(first, span)}
                  <b>{ms(span)}</b>
                </div>
                {group.map((e) => (
                  <button
                    className="obs-row"
                    key={e.id}
                    aria-pressed={e.id === entry?.id}
                    onClick={() => select(e)}
                  >
                    <span title={label(e)}>
                      {e.model ? <Zap size={13} /> : <ChevronRight size={13} />}
                      {label(e)}
                      {e.error && ' · 失败'}
                    </span>
                    {bar(e.start, e.duration)}
                    <span>{ms(e.duration)}</span>
                  </button>
                ))}
              </div>
            )
          })}
        </section>
        {entry && <Inspector key={entry.id} entry={entry} run={run} close={() => select(undefined)} />}
      </div>
    </>
  )
}

export function Observations() {
  const [runs, setRuns] = useState<Run[]>()
  const [role, setRole] = useState('')
  const [filter, change] = useState('')
  const [kindFilter, setKind] = useState('')
  const [state, setState] = useState('')
  const [refresh, load] = useState(0)
  const [fault, setFault] = useState('')
  const [selected, select] = useState<Run>()
  useEffect(() => {
    const ctrl = new AbortController()
    setFault('')
    api<Run[]>('/admin/observations', { signal: ctrl.signal })
      .then((data) => setRuns(data.sort((a, b) => b.start - a.start)))
      .catch((e) => {
        if (!ctrl.signal.aborted) setFault(errorText(e))
      })
    return () => ctrl.abort()
  }, [refresh])
  const calls = runs?.filter(r => r.kind === 'model' || r.kind === 'tool')
  const visible = runs?.filter(
    (r) =>
      (!role || r.entries?.some(e => e.role === role)) &&
      (!kindFilter || r.kind === kindFilter) &&
      (!state || r.failed === (state === 'failed')) &&
      [r.id, r.trace, r.version, r.session, r.call, r.tool, ...(r.entries ?? []).flatMap(e => [label(e), e.name, e.role, roleLabel[e.role]])].some((x) =>
        x?.toLowerCase().includes(filter.trim().toLowerCase()),
      ),
  )
  return (
    <div className="obs">
      {selected ? (
        <Trace run={selected} back={() => select(undefined)} />
      ) : (
        <>
          <div className="obs-head">
            <h1>运行概览</h1>
            <button className="btn btn-quiet" onClick={() => load(refresh + 1)}>
              <RefreshCw size={14} />
              刷新
            </button>
          </div>
          <p className="muted">近 7 天最新 1,000 条记录，概览仅统计模型和工具</p>
          {fault && <ErrorNote message={fault} />}
          {!runs && !fault && <Busy />}
          {calls && calls.length > 0 && <Stats runs={calls} />}
          <section className="obs-list">
            <div className="obs-head">
              <h3>调用记录 <small>{visible?.length}</small></h3>
              <label>
                <Search size={15} />
                <input
                  value={filter}
                  onChange={(e) => change(e.target.value)}
                  placeholder="搜索版本、工具或会话"
                />
              </label>
              <select aria-label="成员" value={role} onChange={e => setRole(e.target.value)}>
                <option value="">全部成员</option>
                {roles.map(r => <option key={r} value={r}>{roleLabel[r]}</option>)}
              </select>
              <select aria-label="调用类型" value={kindFilter} onChange={(e) => setKind(e.target.value)}>
                <option value="">全部类型</option>
                <option value="model">模型请求</option>
                <option value="tool">业务工具</option>
                <option value="runtime">运行事件</option>
                <option value="application">服务异常</option>
              </select>
              <select aria-label="调用状态" value={state} onChange={(e) => setState(e.target.value)}>
                <option value="">全部状态</option>
                <option value="ok">成功</option>
                <option value="failed">失败</option>
              </select>
            </div>
            <div className="admin-table-scroll">
              <table>
                <thead>
                  <tr>
                    {['成员', '操作', '开始时间', '状态', 'Token', '耗时', ''].map((h) => (
                      <th key={h}>{h}</th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {visible?.map((r) => (
                    <tr key={r.id} onClick={() => select(r)}>
                      <td>
                        {r.kind === 'application' ? '服务端' : r.entries?.[0] && <span className="obs-person"><Avatar who={r.entries[0].role}/>{roleLabel[r.entries[0].role]}</span>}
                      </td>
                      <td><b>{r.entries?.[0] ? label(r.entries[0]) : kind(r)}</b>
                        {r.tool && <small>{r.tool}</small>}
                        {r.failed && <small className="failure">{r.entries?.[0]?.error}</small>}
                      </td>
                      <td>{time(r.start)}</td>
                      <td>
                        <span className={'obs-state ' + (r.failed ? 'bad' : '')}>
                          {status(r)}
                        </span>
                      </td>
                      <td>{r.kind === 'model' ? fmt(usage(r.entries ?? [])) : '—'}</td>
                      <td>{['runtime','application'].includes(r.kind) ? '—' : ms(r.duration)}</td>
                      <td>
                        <button>
                          查看详情 <ChevronRight size={14} />
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {visible?.length === 0 && <p className="muted">暂无符合条件的调用</p>}
          </section>
        </>
      )}
    </div>
  )
}
