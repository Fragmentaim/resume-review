import { useEffect, useRef, useState } from 'react'
import { ArrowUp, ChevronDown, Bookmark, Check, CircleDashed, Square, UsersRound, ChevronRight, MessageCircle, PencilLine, ScanSearch, X, ArrowDown } from 'lucide-react'
import { api, errorText, json } from './api'
import { ErrorNote } from './ui'
import { roleLabel as people, type Role as Member, type Location, type Version } from './types'
import { bounds, type Annotation } from './annotations'
import { Avatar } from './Avatar'
import { From, Prose, Tool, chinese, receipt, type Choice, type Chat, type Part } from './TeamActivity'
import { TeamProgress, type Task } from './TeamProgress'
import './team.css'

type Mark = {createdAt: string; id: string; agentId: 'editor' | 'designer'; problem: string; blockIds: string[]; ignored: boolean}
type Match = {createdAt: string; id: string; jobTitle: string; requirements: {requirement: string; matched: boolean; reason: string}[]}
type State = {
  tasks?: Task[]
  working?: Member[]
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

type Props = {
  id: string; state?: State; offline: boolean; selected: string
  preview: () => void; locate: (mark: string) => void; saved: (id: string) => void
}

type View = Member | 'team' | 'group'
const members = Object.keys(people) as Member[]
const starter = [
  {icon: ScanSearch, title: '评审简历', prompt: '帮我评审这份简历，标出原文问题'},
  {icon: PencilLine, title: '优化表达', prompt: '帮我优化这份简历，保留原排版'},
  {icon: MessageCircle, title: '模拟面试', prompt: '请根据我的项目经历，逐个向我提问'},
]
const intro = {
  group: '团队讨论会显示在这里', team: '想先从哪里开始？', advisor: '这次想投什么岗位？', editor: '哪段经历最想写好？',
  designer: '一起看看简历的排版？', reviewer: '需要核实哪处表述？',
}
function optionLabel(option: Choice) {
  return chinese(option.label).replace(/^[A-D][.．、：:)）]\s*/, '').replace(/\s*[（(]recommended[）)]/ig, '')
}
function Question({message, answer, disabled, choose, write}: {
  message: Chat; answer?: Chat; disabled: boolean; choose: (choice: Choice) => void; write: () => void
}) {
  const q = message.data.question
  return <div className="ask-card">
    <div className="ask-caption">{answer ? '已回答' : '需要你确认'}</div>
    {q?.context && <Prose text={q.context}/>}
    <strong>{chinese(q?.prompt ?? message.data.text)}</strong>
    {q?.options?.map(option => {
      const chosen = answer?.data.answer?.option_id === option.id
      return <button className={'answer-option' + (chosen ? ' chosen' : '')} key={option.id} disabled={disabled || !!answer}
        onClick={() => choose(option)}>
        <span>{optionLabel(option)}{option.consequence && <small>{chinese(option.consequence)}</small>}</span>
        {chosen ? <Check size={17}/> : !answer && <ChevronRight size={15}/>}
      </button>
    })}
    {!answer && <button className="own-answer" onClick={write} disabled={disabled}><PencilLine size={14}/>自己填写</button>}
  </div>
}

function publicChat(chat: Chat) {
  return chat.by === 'user' || chat.data.to?.includes('user')
}

function timeline(state: State | undefined, view: View, showMarks: boolean) {
  const messages = state?.messages ?? []
  const tools = new Map<string, Part>()
  const items: {key: string; at: number; chat?: Chat; part?: Part; mark?: Mark; job?: Match}[] = []
  const at = (ts: string) => Date.parse(ts) || 0
  const activity = view === 'team' || view === 'group' ? [] : state?.activity ?? []
  for (const [i,part] of activity.entries()) {
    if (view !== part.actor) continue
    const id = receipt(part)?.id
    if (id && messages.some(m => m.id === id)) {
      tools.set(id,part)
      continue
    }
    if (part.text && messages.some(m => m.by === part.actor && m.data.text.trim() === part.text?.trim())) continue
    items.push({key: part.actor + (part.call ?? part.ts + i), at: at(part.ts), part})
  }
  for (const chat of messages) {
    if (view === 'team' ? publicChat(chat) : view === 'group' || chat.by === view || chat.data.to?.includes(view)) {
      items.push({key: chat.id, at: at(chat.ts), chat, part: tools.get(chat.id)})
    }
  }
  for (const mark of state?.annotations ?? []) {
    if (view === 'team' ? showMarks : view === mark.agentId) items.push({key:mark.id, at:at(mark.createdAt), mark})
  }
  if (view === 'editor') {
    const jobs = state?.jobs ?? []
    for (const job of jobs) items.push({key:job.id, at:at(job.createdAt), job})
  }
  return items.sort((a,b) => a.at-b.at)
}

function MatchCard({job}: {job: Match}) {
  return <div className="team-mark"><strong>{job.jobTitle}</strong>
    {job.requirements.map((item,index) => <div className="match-row" key={index}>
      {item.matched ? <Check size={16}/> : <CircleDashed size={16}/>}
      <details>
        <summary>{item.requirement}<span>{item.matched ? '符合' : '未满足'}<ChevronRight size={13}/></span></summary>
        <small>{item.reason}</small>
      </details>
    </div>)}
  </div>
}

type Sending = {role: Member; text: string; previous?: string}
export function TeamPanel({id, state, offline, selected, locate, preview, saved}: Props) {
  const [target, setTarget] = useState<Member>('advisor')
  const [view, setView] = useState<View>('team')
  const [text, setText] = useState('')
  const overview = useRef<HTMLDivElement>(null)
  const [showMarks, setShowMarks] = useState(false)
  const [reply, setReply] = useState<Chat>()
  const [fault, setFault] = useState('')
  const [busy, setBusy] = useState(false)
  const [pending, setPending] = useState<Sending>()
  const [away, setAway] = useState(false)
  const feed = useRef<HTMLDivElement>(null)
  const channels = useRef<HTMLDetailsElement>(null)
  const input = useRef<HTMLTextAreaElement>(null)
  const composing = useRef(false)
  const follow = useRef(true)
  const route = '/versions/' + id + '/team/'
  const member = view === 'group' ? target : view === 'team' ? 'advisor' : view
  const recipient = reply && reply.by !== 'user' ? reply.by : member
  const messages = state?.messages ?? []
  const items = timeline(state, view, showMarks)
  const lastUser = messages.filter(m => m.by === 'user').at(-1)
  const echoed = pending && lastUser && lastUser.id !== pending.previous
  const working = state?.working ?? []
  const active = working.filter(actor => view === 'group' || actor === member)
  const showPending = pending && (view === 'team' || view === 'group' || view === pending.role)
  if (showPending && !active.includes(pending.role)) active.push(pending.role)
  const disabled = busy || offline || !state
  const bottom = () => {
    const node = feed.current
    if (node) node.scrollTop = node.scrollHeight
    follow.current = true
    setAway(false)
  }

  useEffect(() => {
    if (pending && echoed && (working.includes(pending.role) || messages.some(m => m.by === pending.role && m.ts >= lastUser.ts)
      || state?.activity?.some(p => p.actor === pending.role && Date.parse(p.ts) >= Date.parse(lastUser.ts)))) {
      setPending(undefined)
    }
  }, [pending, state])

  useEffect(() => {
    if (!pending) return
    const timeout = setTimeout(() => setPending(undefined), 60000)
    return () => clearTimeout(timeout)
  }, [pending])

  useEffect(() => {
    if (follow.current) bottom()
  }, [state, pending, view])

  useEffect(() => {
    if (!selected) return
    const mark = state?.annotations.find(a => selected.startsWith(a.id))
    if (!mark) return
    if (view !== mark.agentId) {
      switchView('team')
      setShowMarks(true)
    }
    follow.current = false
    requestAnimationFrame(() => document.getElementById('finding-' + mark.id)?.scrollIntoView({block:'nearest'}))
  }, [selected])

  function closeOverview() {
    overview.current?.querySelectorAll<HTMLDetailsElement>('details[open]').forEach(el => el.open = false)
  }

  function switchView(next: View) {
    closeOverview()
    if (channels.current) channels.current.open = false
    setTarget('advisor')
    setView(next)
    setReply(undefined)
    setShowMarks(false)
    follow.current = true
  }

  function compose(value: string, target?: Chat, role?: View) {
    if (role) switchView(role)
    setReply(target)
    setText(value)
    input.current?.focus()
  }

  async function action(name: string, body: object = {}) {
    setBusy(true)
    setFault('')
    try {
      const version = await api<Version>(route + name, json('POST', {...body, revision: state?.revision}))
      if (name === 'commit') saved(version.id)
      if (name === 'stop') setPending(undefined)
      return true
    } catch (error) {
      setFault(error instanceof TypeError ? '连接失败，请检查网络后重试' : errorText(error))
      return false
    } finally { setBusy(false) }
  }

  async function send(question = reply, choice?: Choice) {
    const role = question && question.by !== 'user' ? question.by : member
    const value = choice ? optionLabel(choice) : text.trim()
    if (disabled || !value) return
    follow.current = true
    setPending({role, text:value, previous:lastUser?.id})
    if (!choice) setText('')
    const ok = await action('send', {role, text:choice ? '' : value, reply:question?.id, option:choice?.id})
    if (ok) setReply(undefined)
    else {
      setPending(undefined)
      if (!choice) setText(value)
    }
    if (!choice) input.current?.focus()
  }

  const matches = new Map((state?.jobs ?? []).map(job => [job.jobTitle.trim(), job]))
  return <section id="team-controls" className="panel team-panel" aria-label="简评团队">
    <header className="team-people">
      <details className="channels" ref={channels} onBlur={e => {
        if (!e.currentTarget.contains(e.relatedTarget)) e.currentTarget.open = false
      }} onKeyDown={e => {if (e.key === 'Escape') e.currentTarget.open = false}}>
        <summary aria-label="切换会话">
          {view === 'group' ? <UsersRound size={20}/> : <Avatar who={member}/>}
          {view === 'group' ? '团队群聊' : view === 'team' ? '简历顾问' : people[member] + '的工作'}
          <ChevronDown size={15}/>
        </summary>
        <div>
          <button onClick={() => switchView('team')}><MessageCircle size={17}/>顾问对话</button>
          <button onClick={() => switchView('group')}><UsersRound size={17}/>团队群聊</button>
          <small>成员与执行过程</small>
          {members.map(role => <button key={role} aria-pressed={view === role} onClick={() => switchView(role)}>
            <span className="person-face"><Avatar who={role}/>{working.includes(role) && <i/>}</span>{people[role]}
          </button>)}
        </div>
      </details>
      <button className="team-stack" aria-label={view === 'team' ? '查看团队群聊' : '返回顾问对话'}
        title={view === 'team' ? '查看团队群聊' : '返回顾问对话'} onClick={() => switchView(view === 'team' ? 'group' : 'team')}>
        {view === 'team' ? members.slice(1).map(role => <Avatar key={role} who={role}/>) : <MessageCircle size={17}/>}
      </button>
    </header>
    <div ref={overview} className="team-overview" onKeyDown={e => {if (e.key === 'Escape') closeOverview()}}>
      <TeamProgress tasks={state?.tasks ?? []}/>
      {!!matches.size && <details className="matches" name="team-info">
        <summary><Bookmark size={14}/>岗位匹配<ChevronDown size={13}/></summary>
        <div>{Array.from(matches.values(),job => <MatchCard job={job} key={job.id}/>)}</div>
      </details>}
      {view === 'team' && !!state?.annotations?.length && <button className="marks-toggle" aria-pressed={showMarks} onClick={() => {
        closeOverview()
        follow.current = showMarks
        setShowMarks(!showMarks)
        requestAnimationFrame(() => {
          if (showMarks) bottom()
          else document.getElementById('finding-' + state.annotations[0].id)?.scrollIntoView({block:'start'})
        })
      }}><MessageCircle size={14}/>{showMarks ? '收起批注' : '批注'} {state.annotations.length}</button>}
    </div>
    <div className="feed-wrap" onPointerDown={closeOverview}>
      <div className="team-feed" ref={feed} role="log" aria-label="对话记录" aria-live="off" onScroll={e => {
        const node = e.currentTarget
        follow.current = node.scrollHeight - node.scrollTop - node.clientHeight < 44
        setAway(!follow.current)
      }}>
        {!items.length && !showPending && !(state?.submitted || state?.accepted) && <div className="welcome">
          <div className="face-stack">{(view === 'team' ? members : [member]).map(role => <Avatar key={role} who={role}/>)}</div>
          <h2>{intro[view]}</h2>
          <p>{view === 'team' ? '告诉我你的目标，或从下面选一件事开始。' : view === 'group' ? '选择输入框下方的成员，直接向他提问。' : '直接给' + people[member] + '发消息'}</p>
          {view === 'team' && <div className="starter-list">{starter.map(({title,icon:Icon,prompt}) =>
            <button key={title} title={prompt} onClick={() => compose(prompt)}><Icon size={15}/>{title}</button>)}</div>}
        </div>}
        {items.map(({key, chat, part, mark, job, at}, i) => {
          const from = chat?.by ?? part?.actor ?? mark?.agentId ?? 'editor'
          const parent = chat?.data.reply_to && messages.find(m => m.id === chat.data.reply_to && (view !== 'team' || publicChat(m)))
          const option = parent && parent.data.question?.options?.find(o => o.id === chat?.data.answer?.option_id)
          const previous = items[i-1]
          const compact = !chat && part && !previous?.chat && previous?.part?.actor === from
          return <article key={key} id={mark ? 'finding-' + mark.id : undefined}
            className={'chat-line ' + (from === 'user' ? 'mine' : from) + (compact ? ' compact' : '')}>
            {!compact && <Avatar who={from}/>}
            <div className="chat-body">
              {!compact && <From by={from} to={chat?.data.to} ts={at ? new Date(at).toISOString() : undefined}/>}
              {chat && (chat.by !== 'user' && chat.data.to?.includes('user') && chat.data.message_mode === 'request_reply' ?
                <Question message={chat} answer={messages.find(m => m.by === 'user' && m.data.reply_to === chat.id)}
                  disabled={disabled} choose={c => void send(chat,c)} write={() => compose(text,chat)}/> :
                <div className="chat-bubble">
                  {parent && <blockquote>{chinese(parent.data.question?.prompt ?? parent.data.text)}</blockquote>}
                  <Prose text={option ? optionLabel(option) : chat.data.answer?.text ?? chat.data.text}/>
                </div>)}
              {part?.tool && <Tool part={part} version={id}/>}
              {part?.text && <Prose text={part.text}/>}
              {mark && <div className={'team-mark' + (selected.startsWith(mark.id) ? ' active' : '')}>
                <strong>{mark.ignored ? '已忽略' : '原文批注'}</strong><Prose text={mark.problem}/>
                <div className="mark-actions">
                  {!mark.ignored && <>
                    {!!mark.blockIds.length && <button onClick={() => locate(mark.id+'-l0')}>定位原文</button>}
                    <button onClick={() => compose('想讨论这条批注：' + mark.problem, undefined, mark.agentId)}>讨论</button>
                    <button onClick={() => compose('请帮我修改这个问题：' + mark.problem, undefined, 'team')}>帮我修改</button>
                  </>}
                  <button disabled={busy} onClick={() => void action('ignore', {id:mark.id, ignored:!mark.ignored})}>{mark.ignored ? '恢复' : '忽略'}</button>
                </div>
              </div>}
              {job && <MatchCard job={job}/>}
            </div>
          </article>
        })}
        {!!state?.pages && view === 'team' && (state.submitted || state.accepted) && <article className="team-mark">
          <strong>{state.accepted ? '已采纳 · 草稿' : '候选稿待确认'}</strong>
          <button className="view-draft" onClick={preview}>查看排版 <ChevronRight size={14}/></button>
          <div className="mark-actions">
            {state.submitted && <>
              <button disabled={busy} onClick={() => void action('reject')}>拒绝</button>
              <button disabled={busy} onClick={() => void action('accept')}>采纳到草稿</button>
            </>}
            {state.accepted && <button disabled={busy} onClick={() => void action('commit')}>保存为新版本</button>}
          </div>
        </article>}
        {showPending && !echoed && <article className="chat-line mine">
          <Avatar who="user"/><div className="chat-body"><From by="user" to={[pending.role]}/><div className="chat-bubble"><Prose text={pending.text}/></div></div>
        </article>}
        {active.map(role => <div className="thinking" key={role} role="status"><Avatar who={role}/>{people[role]}正在思考<span><i/><i/><i/></span></div>)}
      </div>
      {away && <button className="to-bottom" aria-label="回到最新消息" onClick={bottom}><ArrowDown size={17}/></button>}
    </div>
    {offline && <ErrorNote message="团队连接中断，正在重连…" />}
    {fault && <ErrorNote message={fault}/>}
    <form className="composer" onSubmit={e => {e.preventDefault(); void send()}}>
      {reply && <button className="answering" type="button" onClick={() => setReply(undefined)}><span>回复{people[recipient]} · {reply.data.question?.prompt ?? reply.data.text}</span><X size={14}/></button>}
      <textarea readOnly={busy} ref={input} aria-label="发送消息" rows={2} maxLength={12000} placeholder={'发给' + people[recipient]} value={text}
        onCompositionStart={() => {composing.current=true}} onCompositionEnd={() => {composing.current=false}}
        onKeyDown={e => {
          if (e.key !== 'Enter' || e.shiftKey || composing.current || e.nativeEvent.isComposing || e.nativeEvent.keyCode === 229) return
          e.preventDefault()
          if (!e.repeat) e.currentTarget.form?.requestSubmit()
        }} onChange={e => setText(e.target.value)}/>
      <footer>
        <span className="recipient"><Avatar who={recipient}/>{view === 'group' && !reply ?
          <select value={target} aria-label="提及成员" onChange={e => setTarget(e.target.value as Member)}>
            {members.map(role => <option key={role} value={role}>@{people[role]}</option>)}
          </select> : people[recipient]}</span>
        <span className="key-guide">回车发送 · ⇧ 加回车换行</span>
        {(pending || working.length > 0) && <button type="button" className="stop-team" aria-label="停止整个团队" title="停止整个团队" disabled={busy} onClick={() => void action('stop')}><Square fill="currentColor" size={12}/></button>}
        <button type="submit" className="send-team" aria-label="发送" disabled={!text.trim() || disabled}><ArrowUp size={18} strokeWidth={2.5}/></button>
      </footer>
    </form>
  </section>
}
