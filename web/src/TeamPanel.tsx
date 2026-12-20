import { useEffect, useRef, useState } from 'react'
import { ArrowUp, Check, CircleDashed, Square } from 'lucide-react'
import { api, errorText, json } from './api'
import { ErrorNote } from './ui'
import { roleLabel as people, type Role as Member, type Location, type Version } from './types'
import { bounds, type Annotation } from './annotations'
import './team.css'

type Chat = {id: string; by: Member | 'user'; data: {text: string; to: string[] | null; message_mode: string}}
type Mark = {id: string; agentId: 'editor' | 'designer'; problem: string; blockIds: string[]; ignored: boolean}
type Match = {id: string; jobTitle: string; requirements: {requirement: string; matched: boolean; reason: string}[]}
type Part = {actor: Member; text?: string; tool?: string; call?: string; status?: 'running' | 'done' | 'failed'}
type State = {
  activity: Part[]
  messages: Chat[]; annotations: Mark[]; locations: Record<string, Location>; jobs: Match[]
  revision: string; pages: number; submitted: boolean; accepted: boolean
}

export function useTeam(id?: string) {
  const [snapshot, setSnapshot] = useState<{id: string; state: State}>()
  const [offline, setOffline] = useState(false)
  useEffect(() => {
    if (!id) return
    setOffline(false)
    const stream = new EventSource('/api/versions/' + id + '/team/events')
    stream.onmessage = event => {
      setOffline(false)
      setSnapshot({id, state: JSON.parse(event.data)})
    }
    stream.onerror = () => setOffline(true)
    return () => stream.close()
  }, [id])
  const state = snapshot?.id === id ? snapshot?.state : undefined
  const annotations: Annotation[] = []
  for (const mark of state?.annotations ?? []) {
    if (mark.ignored) continue
    mark.blockIds.forEach((block, i) => {
      const place = state?.locations[block]
      if (place) annotations.push({
        ...place, id: mark.id + '-l' + i, annotationId: mark.id, box: bounds(place.quad),
        style: mark.agentId, text: mark.problem, locationCount: mark.blockIds.length,
      })
    })
  }
  return {state, offline, annotations}
}

function visible(message: Chat, member: Member) {
  const {by, data} = message
  if (member === 'advisor') return by === 'user' || data.to?.includes('user')
  return by === member || data.to?.includes(member)
}

type Props = {
  id: string; state?: State; offline: boolean; selected: string
  locate: (mark: string) => void; saved: (id: string) => void
}

export function TeamPanel({id, state, offline, selected, locate, saved}: Props) {
  const [member, setMember] = useState<Member>('advisor')
  const [text, setText] = useState('')
  const [reply, setReply] = useState('')
  const [fault, setFault] = useState('')
  const [busy, setBusy] = useState(false)
  const feed = useRef<HTMLDivElement>(null)
  const input = useRef<HTMLTextAreaElement>(null)
  const route = '/versions/' + id + '/team/'
  const messages = state?.messages?.filter(m => visible(m, member)) ?? []
  const activity = state?.activity?.filter(item => item.actor === member) ?? []
  const marks = state?.annotations?.filter(m => member === 'advisor' || member === m.agentId) ?? []

  useEffect(() => {
    const pane = feed.current
    if (pane && messages.length) pane.scrollTop = pane.scrollHeight
  }, [member, messages.length])

  function compose(role: Member, value: string, question = '') {
    setMember(role)
    setReply(question)
    setText(value)
    input.current?.focus()
  }

  async function action(name: string, body: object = {}) {
    setBusy(true)
    setFault('')
    try {
      const version = await api<Version>(route + name, json('POST', {...body, revision: state?.revision}))
      if (name === 'commit') saved(version.id)
      if (name === 'send') compose(member, '')
    } catch (error) { setFault(errorText(error)) }
    finally { setBusy(false) }
  }

  return <section id="team-controls" className="panel team-panel" aria-label="简评团队">
    <header>
      <div role="group" aria-label="选择对话成员">
        {(Object.keys(people) as Member[]).map(role =>
          <button key={role} aria-pressed={role === member} onClick={() => {setMember(role); setReply('')}}>{people[role]}</button>)}
      </div>
      <button className="icon-btn" aria-label="停止整个团队" title="停止整个团队" disabled={busy} onClick={() => void action('stop')}><Square size={14}/></button>
    </header>
    <div className="team-feed" ref={feed}>
      {!messages.length && <p className="team-hint">{member === 'advisor' ? '想先聊聊哪段经历？' : '直接向' + people[member] + '提问'}</p>}
      {!messages.length && member === 'advisor' && <div className="team-suggestions">
        {['帮我评审这份简历，标出原文问题', '帮我优化这份简历，保留原排版'].map(prompt =>
          <button type="button" key={prompt} onClick={() => compose(member, prompt)}>{prompt}</button>)}
      </div>}
      {messages.map(({id, by, data}) => <article key={id} className={by === 'user' ? 'mine' : ''}>
        {by !== 'user' && <small>{people[by]}</small>}
        <p>{data.text}</p>
        {by !== 'user' && data.to?.includes('user') && data.message_mode === 'request_reply' &&
          <button className="btn btn-quiet" onClick={() => compose(by, '', id)}>回答</button>}
      </article>)}
      {!!activity.length && <details className="team-history">
        <summary>{people[member]}的执行过程 · {activity.length}</summary>
        {activity.map((item, index) => item.tool ?
          <p key={item.call}><code>{item.tool}</code> · {item.status === 'done' ? '已完成' : item.status === 'failed' ? '失败' : '调用中'}</p> :
          <p key={index}>{item.text}</p>)}
      </details>}
      {marks.map(mark => <article className={'team-mark' + (selected.startsWith(mark.id) ? ' active' : '')} id={'finding-' + mark.id} key={mark.id}>
        <small>{people[mark.agentId]} · {mark.ignored ? '已忽略' : '原文批注'}</small>
        <p>{mark.problem}</p>
        {!mark.ignored && <>
          {mark.blockIds.length > 0 && <button onClick={() => locate(mark.id + '-l0')}>定位</button>}
          <button onClick={() => compose(mark.agentId, '想讨论这条批注：' + mark.problem)}>讨论</button>
          <button onClick={() => compose('advisor', '请帮我修改这个问题：' + mark.problem)}>让 AI 修改</button>
        </>}
        <button disabled={busy} onClick={() => void action('ignore', {id: mark.id, ignored: !mark.ignored})}>{mark.ignored ? '恢复' : '忽略'}</button>
      </article>)}
      {(member === 'advisor' || member === 'editor') && state?.jobs?.map(job => <article className="team-mark" key={job.id}>
        <strong>{job.jobTitle}</strong>
        {job.requirements.map((item, index) => <div className="match-row" key={index}>
          {item.matched ? <Check size={16}/> : <CircleDashed size={16}/>}
          <div>{item.requirement}<small>{item.matched ? '符合' : '未满足'} · {item.reason}</small></div>
        </div>)}
      </article>)}
      {!!state?.pages && <article className="team-mark">
        <strong>{state.accepted ? '已采纳 · 草稿' : state.submitted ? '候选稿 · 等待确认' : '试排预览'}</strong>
        {Array.from({length: state.pages}, (_, page) =>
          <img key={page} src={'/api' + route + 'preview?revision=' + state.revision + '&page=' + (page + 1)} alt={'草稿第 ' + (page + 1) + ' 页'}/>)}
        {state.submitted && <>
          <button disabled={busy} onClick={() => void action('reject')}>拒绝</button>
          <button disabled={busy} onClick={() => void action('accept')}>采纳到草稿</button>
        </>}
        {state.accepted && <button disabled={busy} onClick={() => void action('commit')}>保存为新版本</button>}
      </article>}
    </div>
    {offline && <ErrorNote message="团队连接中断，正在重连…" />}
    {fault && <ErrorNote message={fault}/>}
    {reply && <button className="btn btn-quiet" onClick={() => setReply('')}>正在回答{people[member]} · 取消关联</button>}
    <form onSubmit={event => {event.preventDefault(); void action('send', {role: member, text, reply})}}>
      <textarea disabled={busy} ref={input} aria-label="发送消息" rows={2} maxLength={12000} placeholder={'发给' + people[member]} value={text} onChange={event => setText(event.target.value)} />
      <button className="icon-btn" aria-label="发送" disabled={!text.trim() || busy || offline || !state}><ArrowUp size={19}/></button>
    </form>
  </section>
}
