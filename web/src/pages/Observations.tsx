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
  attempt?: number
  ttft?: number
  input?: number
  output?: number
  cached?: number
  error?: string
}
type Run = {
  id: string
  kind: string
  trace: string
  start: number
  duration: number
  failed: boolean
  entries: Entry[] | null
}
type Payload = { context?: string; input: unknown; output: unknown; callId?: string }
const time = (n: number) => new Date(n).toLocaleString('sv-SE').slice(5)
const ms = (n: number) => (n >= 1000 ? (n / 1000).toFixed(2) + ' s' : n.toFixed(n < 10 ? 2 : 0) + ' ms')
const fmt = (n: number) => n.toLocaleString('en-US')
const sum = (calls: Entry[], key: 'input' | 'output' | 'cached') =>
  calls.reduce((s, c) => s + (c[key] ?? 0), 0)
const usage = (calls: Entry[]) => sum(calls, 'input') + sum(calls, 'output')
const roles = Object.keys(roleLabel) as Role[]
const kind = (run: Run) => (run.kind === 'review' ? '简历评审' : 'AI 改稿')
const tools: Record<string, string> = {
  add_layout_finding: '提交排版意见',
  add_content_finding: '提交内容意见',
  add_job_match_result: '核对岗位要求',
  read_file: '读取草稿',
  write_file: '写入草稿',
  edit_file: '修改草稿',
  render_resume: '渲染简历',
  select_render: '选定改稿',
}
const label = (e: Entry) => e.model || tools[e.name] || e.name

function Stats({ runs }: { runs: Run[] }) {
  const durations = runs.map((r) => r.duration).sort((a, b) => a - b)
  const calls = runs.flatMap((r) => r.entries ?? []).filter((e) => e.model)
  const input = sum(calls, 'input')
  const failed = runs.filter((r) => r.failed).length
  const samples = calls.filter((e) => e.ttft !== undefined)
  const cards = [
    { icon: Layers3, title: '任务总数', value: fmt(runs.length), hint: failed + ' 次失败' },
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
      title: '平均首包时间',
      value: samples.length ? ms(samples.reduce((s, e) => s + e.ttft!, 0) / samples.length) : '—',
      hint: 'TTFT · ' + samples.length + ' 次采样',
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
            任务趋势 <small>近 7 个自然日</small>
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
            Agent 平均调用跨度 <small>首个调用至末次返回</small>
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

function JsonBlock({ data }: { data: unknown }) {
  if (typeof data === 'string') {
    try {
      data = JSON.parse(data)
    } catch {
      return <pre>{String(data)}</pre>
    }
  }
  if (!data || typeof data !== 'object') return <pre>{JSON.stringify(data)}</pre>
  return (
    <>
      {Object.entries(data).map(([key, value]) => (
        <details key={key} open={Boolean(value) && ['content', 'messages', 'tool_calls', 'arguments'].includes(key)}>
          <summary>
            {key} {Array.isArray(value) && ' · ' + value.length}
          </summary>
          <pre>{typeof value === 'string' ? value : JSON.stringify(value, expandArguments, 2)}</pre>
        </details>
      ))}
    </>
  )
}

function Inspector({ run, entry, close }: { run: Run; entry: Entry; close: () => void }) {
  const [payload, setPayload] = useState<Payload>()
  const [fault, setFault] = useState('')
  const [tab, setTab] = useState<'input' | 'output'>('input')
  useEffect(() => {
    const ctrl = new AbortController()
    api<Payload>('/admin/observations/' + run.id + '/' + entry.id, { signal: ctrl.signal })
      .then(setPayload)
      .catch((e) => {
        if (!ctrl.signal.aborted) setFault(errorText(e))
      })
    return () => ctrl.abort()
  }, [run.id, entry.id])
  return (
    <aside className="obs-inspect">
      <div className="obs-head">
        <h3>{label(entry)}</h3>
        <button aria-label="关闭详情" onClick={close}>
          <X size={17} />
        </button>
      </div>
      <code>Span · {entry.id}</code>
      <div className="obs-meta">
        <span>
          耗时 <b>{ms(entry.duration)}</b>
        </span>
        {entry.model && (
          <>
            <span>
              TTFT <b>{entry.ttft ? ms(entry.ttft) : '—'}</b>
            </span>
            <span>第 {entry.attempt} 次尝试</span>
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
      <nav className="obs-nav">
        {(['input', 'output'] as const).map((t) => (
          <button key={t} aria-pressed={tab === t} onClick={() => setTab(t)}>
            {t === 'input' ? '输入 Input' : '输出 Output'}
          </button>
        ))}
      </nav>
      {fault ? (
        <ErrorNote message={fault} />
      ) : payload ? (
        <div className="obs-json">
          {tab === 'input' && payload.context && (
            <details open>
              <summary>用户补充信息</summary>
              <pre>{payload.context}</pre>
            </details>
          )}
          <JsonBlock data={payload[tab]} />
        </div>
      ) : (
        <Busy />
      )}
    </aside>
  )
}

function Trace({ run, back }: { run: Run; back: () => void }) {
  const entries = run.entries ?? []
  const [entry, select] = useState<Entry>()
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
        <span className={'obs-state ' + (run.failed ? 'bad' : '')}>{run.failed ? '失败' : '成功'}</span>
      </div>
      <div className="obs-info">
        <code>Trace · {run.trace}</code>
        <code>Run · {run.id}</code>
        <b>{ms(run.duration)}</b>
        <b>{fmt(usage(entries))} tokens</b>
      </div>
      <div className={'obs-split' + (entry ? ' selected' : '')}>
        <section className="obs-trace">
          <h3>
            调用链 <small>{entries.length} 次调用 · 点击查看输入输出</small>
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
          {!entries.length && <p className="muted">任务没有产生模型或工具调用。</p>}
        </section>
        {entry && <Inspector key={entry.id} entry={entry} run={run} close={() => select(undefined)} />}
      </div>
    </>
  )
}

export function Observations() {
  const [runs, setRuns] = useState<Run[]>()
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
  const visible = runs?.filter(
    (r) =>
      (!kindFilter || r.kind === kindFilter) &&
      (!state || r.failed === (state === 'failed')) &&
      [r.id, r.trace, ...(r.entries ?? []).map((e) => e.model ?? '')].some((x) =>
        x.toLowerCase().includes(filter.trim().toLowerCase()),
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
          <p className="muted">阿里云 ARMS · 近 7 天最新 1,000 个 Span 内的评审与改稿 · 本地时间</p>
          {fault && <ErrorNote message={fault} />}
          {!runs && !fault && <Busy />}
          {runs && runs.length > 0 && <Stats runs={runs} />}
          <section className="obs-list">
            <div className="obs-head">
              <h3>任务记录</h3>
              <label>
                <Search size={15} />
                <input
                  value={filter}
                  onChange={(e) => change(e.target.value)}
                  placeholder="任务 ID、Trace ID 或模型"
                />
              </label>
              <select aria-label="任务类型" value={kindFilter} onChange={(e) => setKind(e.target.value)}>
                <option value="">全部类型</option>
                <option value="review">简历评审</option>
                <option value="revise">AI 改稿</option>
              </select>
              <select aria-label="任务状态" value={state} onChange={(e) => setState(e.target.value)}>
                <option value="">全部状态</option>
                <option value="ok">成功</option>
                <option value="failed">失败</option>
              </select>
            </div>
            <div className="admin-table-scroll">
              <table>
                <thead>
                  <tr>
                    {['任务 / Run ID', '开始时间', '状态', '模型请求', 'Token', '耗时', ''].map((h) => (
                      <th key={h}>{h}</th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {visible?.map((r) => (
                    <tr key={r.id} onClick={() => select(r)}>
                      <td>
                        <b>{kind(r)}</b> <code>{r.id.slice(0, 8)}</code>
                      </td>
                      <td>{time(r.start)}</td>
                      <td>
                        <span className={'obs-state ' + (r.failed ? 'bad' : '')}>
                          {r.failed ? '失败' : '成功'}
                        </span>
                      </td>
                      <td>{r.entries?.filter((e) => e.model).length ?? 0}</td>
                      <td>{fmt(usage(r.entries ?? []))}</td>
                      <td>{ms(r.duration)}</td>
                      <td>
                        <button>
                          查看链路 <ChevronRight size={14} />
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {visible?.length === 0 && <p className="muted">暂无符合条件的任务</p>}
          </section>
        </>
      )}
    </div>
  )
}
