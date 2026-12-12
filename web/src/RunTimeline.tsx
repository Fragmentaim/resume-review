import { useEffect, useRef, useState } from 'react'
import { ChevronDown, ListTree, Pause, Play, RotateCcw } from 'lucide-react'
import { roleLabel, type Activity, type Event } from './types'

const tools: Record<string, string> = {
  add_layout_finding: '提交排版意见', add_content_finding: '提交内容意见', add_job_match_result: '核对岗位要求',
  read_file: '读取草稿', write_file: '写入草稿', edit_file: '修改草稿', render_resume: '渲染简历', select_render: '选定改稿',
}

function ActivityRow({activity}: {activity: Activity}) {
  const { kind, agent, tool, text, error, result, durationMs } = activity
  const name = roleLabel[agent]
  if (kind === 'message') return <><b>{name} · 模型回复</b><span className="trace-state">{activity.model}</span><p>{text}</p></>
  if (kind === 'model_error') return <><b>{name} · 模型调用失败</b><p className="trace-error">{error}</p></>
  const started = kind === 'tool_started'
  const action = tool ? tools[tool] : '工具调用'
  return <>
    <b>{name} · {action}</b>
    <span className={error ? 'trace-error' : 'trace-state'}>
      {started ? '开始' : error ? '失败' : '完成'}{!started && ' · ' + (durationMs ?? 0) + ' ms'}
    </span>
    {error && <p className="trace-error">{error}</p>}
    {tool && !started && <details className="trace-data">
      <summary>{tool} · {error ? '失败原因' : '参数与结果'}</summary>
      <pre>{JSON.stringify(error ? {error} : { arguments: activity.arguments ?? {}, result }, null, 2)}</pre>
    </details>}
  </>
}

function EventRow({event}: {event: Event}) {
  switch (event.type) {
    case 'RUN_STARTED': return <b>已提交任务</b>
    case 'STEP_STARTED': return <b>{roleLabel[event.stepName]}开始</b>
    case 'STEP_FINISHED': return <b>{roleLabel[event.stepName]}完成</b>
    case 'RUN_ERROR': return <p className="trace-error">{event.message}</p>
    case 'RUN_FINISHED': return <b>{event.result?.versionNo ? '已保存 V' + event.result.versionNo : '评审完成'}</b>
    case 'CUSTOM':
      if (event.name === 'resume.activity') return <ActivityRow activity={event.value} />
      if (event.name === 'resume.rendered') return <b>已生成 {event.value.pageCount} 页预览</b>
      return <><b>{roleLabel[event.value.agent]} · 已保存意见</b><p>{event.value.payload.problem ?? event.value.payload.requirement}</p></>
  }
}

export function RunTimeline({events, active}: {events: Event[]; active: boolean}) {
  const [expanded, setExpanded] = useState<boolean>()
  const [cursor, setCursor] = useState<number>()
  const [playing, setPlaying] = useState(false)
  const list = useRef<HTMLOListElement>(null)
  const follow = useRef(true)
  const open = expanded ?? active
  const count = cursor ?? events.length
  useEffect(() => {
    if (!playing) return
    if (count >= events.length) { setPlaying(false); return }
    const timer = window.setTimeout(() => setCursor(count + 1), 850)
    return () => window.clearTimeout(timer)
  }, [count, playing, events.length])
  useEffect(() => {
    const node = list.current
    if (node && follow.current) node.scrollTop = node.scrollHeight
  }, [count, open])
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
          follow.current = true
          setPlaying(!playing)
        }}>{playing ? <Pause size={14} /> : <Play size={14} />}</button>
        <input aria-label="回放进度" type="range" min={1} max={events.length} value={count} onChange={event => {
          follow.current = true
          setPlaying(false)
          setCursor(Number(event.target.value))
        }} />
        <span>{count} / {events.length}</span>
        <button type="button" className="icon-btn" aria-label="显示全部记录" onClick={() => {
          setPlaying(false)
          setCursor(undefined)
          follow.current = true
        }}><RotateCcw size={14} /></button>
      </div>}
      <ol className="trace-list" ref={list} aria-label="执行记录" onScroll={event => {
        const el = event.currentTarget
        follow.current = el.scrollHeight - el.clientHeight - el.scrollTop < 20
      }}>
        {events.slice(0, count).map((item, index) => <li key={index}>
          <time>{((item.timestamp - events[0].timestamp) / 1000).toFixed(1)}s</time>
          <div><EventRow event={item} /></div>
        </li>)}
      </ol>
    </>}
  </div>
}
