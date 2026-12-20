import { useEffect, useRef, useState } from 'react'
import { ChevronDown, ListTree, Pause, Play, RotateCcw } from 'lucide-react'
import { reviewRoles, roleLabel, type Run, type Role, type Activity, type Event } from './types'

const tools: Record<string, string> = {
  add_layout_finding: '提交排版意见', add_content_finding: '提交内容意见', add_job_match_result: '核对岗位要求',
  read_file: '读取草稿', write_file: '写入草稿', edit_file: '修改草稿', render_resume: '渲染简历', select_render: '选定改稿',
}

function ActivityRow({activity}: {activity: Activity}) {
  const { kind, tool, text, error, result, durationMs } = activity
  if (kind === 'message') return <p>{text}</p>
  if (kind === 'model_error') return <><b>模型调用失败</b><p className="trace-error">{error}</p></>
  const started = kind === 'tool_started'
  const action = tool ? tools[tool] : '工具调用'
  return <>
    <b>{action}</b>
    <span className={error ? 'trace-error' : 'trace-state'}>
      {started ? '执行中' : error ? '失败' : '完成'}{!started && ' · ' + (durationMs ?? 0) + ' ms'}
    </span>
    {error && <p className="trace-error">{error}</p>}
    {tool && !started && <details className="trace-data">
      <summary>{tool} · {error ? '失败原因' : '参数与结果'}</summary>
      <pre>{JSON.stringify(error ? {error} : { arguments: activity.arguments ?? {}, result }, null, 2)}</pre>
    </details>}
  </>
}

function AgentLane({role, events, active, text}: {
  role: Role; events: Event[]; active: boolean; text?: string
}) {
  const [collapsed, setCollapsed] = useState(false)
  const list = useRef<HTMLOListElement>(null)
  const follow = useRef(true)
  const rows: Activity[] = []
  const calls = new Map<string, number>()
  let started = false
  let done = false
  for (const event of events) {
    if (event.type === 'STEP_STARTED' && event.stepName === role) started = true
    if (event.type === 'STEP_FINISHED' && event.stepName === role) done = true
    if (event.type !== 'CUSTOM' || event.name !== 'resume.activity' || event.value.agent !== role) continue
    const activity = event.value
    const id = activity.callId
    if (id && activity.kind === 'tool_started') calls.set(id, rows.length)
    const index = id && activity.kind === 'tool_finished' ? calls.get(id) : undefined
    if (index === undefined) rows.push(activity)
    else rows[index] = activity
  }
  useEffect(() => {
    const node = list.current
    if (node && follow.current) node.scrollTop = node.scrollHeight
  }, [events.length, text, collapsed])
  const status = done ? '完成' : !active ? '未完成' : started ? '进行中' : '等待'
  return <section className={'agent-lane lane-' + role}>
    <button className="agent-heading" aria-expanded={!collapsed} onClick={() => setCollapsed(!collapsed)}>
      <span className="lane-dot"/>{roleLabel[role]}<small>{status}</small><ChevronDown size={14}/>
    </button>
    {!collapsed && (rows.length > 0 || text) && <ol className="trace-list" ref={list} aria-label={roleLabel[role] + '执行记录'} onScroll={event => {
      const el = event.currentTarget
      follow.current = el.scrollHeight - el.clientHeight - el.scrollTop < 20
    }}>
      {rows.map((activity, i) => <li key={i}><ActivityRow activity={activity} /></li>)}
      {text && <li className="live-text">{text}</li>}
    </ol>}
  </section>
}

export function RunTimeline({events, active, run, text}: {
  events: Event[]; active: boolean; run: Run; text: Partial<Record<Role, string>>
}) {
  const roles: readonly Role[] = run.kind === 'revise' ? ['revision'] : run.reviewContext?.trim() ? reviewRoles : ['layout', 'content']
  const [expanded, setExpanded] = useState<boolean>()
  const [cursor, setCursor] = useState<number>()
  const [playing, setPlaying] = useState(false)
  const open = expanded ?? active
  const count = cursor ?? events.length
  useEffect(() => {
    if (!playing) return
    if (count >= events.length) { setPlaying(false); return }
    const timer = window.setTimeout(() => setCursor(count + 1), 850)
    return () => window.clearTimeout(timer)
  }, [count, playing, events.length])
  const visible = events.slice(0, count)
  if (!events.length) return null
  return <div className="trace">
    <button type="button" className="trace-toggle" aria-expanded={open} onClick={() => {
      setExpanded(!open)
      setPlaying(false)
    }}>
      <ListTree size={16} />执行过程<span>{active ? '实时' : events.length + ' 条记录'}</span><ChevronDown size={15} />
    </button>
    {open && <>
      {!active && <div className="trace-controls">
        <button type="button" className="icon-btn" aria-label={playing ? '暂停回放' : '播放过程'} onClick={() => {
          if (count >= events.length) setCursor(1)
          setPlaying(!playing)
        }}>{playing ? <Pause size={14} /> : <Play size={14} />}</button>
        <input aria-label="回放进度" type="range" min={1} max={events.length} value={count} onChange={event => {
          setPlaying(false)
          setCursor(Number(event.target.value))
        }} />
        <span>{count} / {events.length}</span>
        <button type="button" className="icon-btn" aria-label="显示全部记录" onClick={() => {
          setPlaying(false)
          setCursor(undefined)
        }}><RotateCcw size={14} /></button>
      </div>}
      {roles.map(role => <AgentLane key={role} role={role} events={visible} active={active || count < events.length} text={active ? text[role] : undefined} />)}
    </>}
  </div>
}
