import { ChevronDown, ChevronLeft, ChevronRight, CircleCheck, Clock3, FilePenLine, Lightbulb, LocateFixed, ScanLine, Sparkles, Target, TextSelect } from 'lucide-react'
import { useRef, useState, type FormEvent, type ReactNode } from 'react'
import { findingLocations, findingText } from './annotations'
import { RunTimeline } from './RunTimeline'
import { Busy, ErrorNote, StatusChip } from './ui'
import { isRunning, reviewRoles, roleLabel, statusLabel, timestamp, type Event, type Finding, type ReviewFilter, type Role, type Run, type Scores, type Snapshot } from './types'

const roleIcon = { layout: ScanLine, content: TextSelect, job: Target, revision: FilePenLine }
const matchText = { met: '满足', partial: '部分满足', unknown: '证据不足', unmet: '未满足' }
const requirementText = { gate: '硬门槛', required: '必需', standard: '常规', preferred: '加分项' }

export function ScoreGrid({scores, baseline}: {scores?: Scores; baseline?: Scores}) {
  if (!scores) return null
  const rows = [
    {role: 'layout', value: scores.layout, previous: baseline?.layout, suffix: '/10', title: '排版'},
    {role: 'content', value: scores.content, previous: baseline?.content, suffix: '/10', title: '内容'},
    {role: 'job', value: scores.jobMatch, previous: baseline?.jobMatch, suffix: '%', title: '岗位匹配'},
  ] as const
  return <div className="scores">{rows.map(({role, title, value, previous, suffix}) => {
    const Icon = roleIcon[role]
    const delta = value !== undefined && previous !== undefined ? Math.round((value - previous) * 100) / 100 : undefined
    return <div className={'score score-' + role} key={role}>
      <span className="score-label"><Icon size={15} />{title}</span>
      <div className="score-number">{value ?? '—'}{value !== undefined && <small>{suffix}</small>}</div>
      {delta !== undefined && <span className={'score-delta ' + (delta < 0 ? 'score-down' : '')}>原版 {previous}{suffix}（{delta > 0 ? '+' : ''}{delta}）</span>}
      {role === 'job' && value === undefined && <span className="score-delta">{scores.hasJD ? '仅有硬门槛' : '未提供明确 JD'}</span>}
    </div>
  })}</div>
}

function StageRows({run, stages}: {run: Run; stages: Partial<Record<Role, 'active' | 'done'>>}) {
  const roles: readonly Role[] = run.kind === 'revise' ? ['revision'] : run.reviewContext?.trim() ? reviewRoles : ['layout', 'content']
  return <div className="stages" aria-label="智能体进度">{roles.map(role => {
    const stage = run.status === 'succeeded' ? 'done' : stages[role]
    const Icon = roleIcon[role]
    return <div className={'stage ' + (stage ?? '')} key={role}><Icon size={16} /><span>{roleLabel[role]}</span>
      {stage === 'active' && isRunning(run.status) ? <Busy label="进行中" />
        : stage === 'done' ? <span className="stage-done"><CircleCheck size={14} />完成</span> : <span className="muted">{isRunning(run.status) ? '等待' : '未完成'}</span>}
    </div>
  })}</div>
}

type FindingSelection = {selected: string; locate: (id: string, page?: number) => void; clearLocation: () => void}

function FindingLocationControl({finding, selected, locate, clearLocation}: FindingSelection & {finding: Finding}) {
  const locations = findingLocations(finding)
  const locateButton = useRef<HTMLButtonElement>(null)
  const index = locations.findIndex(location => location.id === selected)
  const active = locations.length > 1 && index >= 0
  const target = locations[Math.max(0, index)]

  function goTo(index: number) {
    const location = locations[index]
    if (location) locate(location.id, location.pageNo)
  }
  function returnToFinding() {
    clearLocation()
    window.requestAnimationFrame(() => {
      locateButton.current?.scrollIntoView({block: 'center'})
      locateButton.current?.focus({preventScroll: true})
    })
  }

  if (!target) {
    const page = finding.payload.pageNo
    return page ? <button type="button" className="locate" onClick={() => locate(finding.id, page)}>
      <LocateFixed size={15} aria-hidden="true" />定位第 {page} 页
    </button> : null
  }
  const label = active ? `第 ${index + 1} 处 / 共 ${locations.length} 处`
    : locations.length > 1 ? `查看 ${locations.length} 处` : `定位第 ${target.pageNo} 页`
  return <div className="finding-locations">
    <div className={'finding-locator' + (active ? ' navigating' : '')} role="group" aria-label="建议定位">
      {active && <button key="previous" type="button" className="locate location-step" aria-label="上一处"
        aria-disabled={index === 0} onClick={() => goTo(index - 1)}><ChevronLeft size={17} aria-hidden="true" /></button>}
      <button key="current" ref={locateButton} type="button" className="locate" onClick={() => locate(target.id, target.pageNo)}>
        <LocateFixed size={15} aria-hidden="true" />{label}
      </button>
      {active && <>
        <button key="next" type="button" className="locate location-step" aria-label="下一处"
          aria-disabled={index === locations.length - 1} onClick={() => goTo(index + 1)}><ChevronRight size={17} aria-hidden="true" /></button>
        <button key="back" type="button" className="locate location-return" onClick={returnToFinding}>返回建议</button>
      </>}
    </div>
  </div>
}

function FindingCard({finding, selected, locate, clearLocation}: FindingSelection & {finding: Finding}) {
  const data = finding.payload
  const Icon = roleIcon[finding.agent]
  const match = finding.agent === 'job'
  const {problem, suggestion} = findingText(finding)
  const current = selected === finding.id || selected.startsWith(finding.id + '-e') || selected.startsWith(finding.id + '-l')
  return <article id={'finding-' + finding.id} className={'finding finding-' + finding.agent + (current ? ' pinned' : '')}>
    <div className="finding-meta"><span><Icon size={14} />{roleLabel[finding.agent]}</span>
      {match ? <span className="finding-tag">{data.kind && requirementText[data.kind]} · {data.status && matchText[data.status]}</span>
        : <>{data.priority === 'high' && <span className="finding-tag priority">优先处理</span>}
          {data.deductPoints !== undefined && <span className="deduct">−{data.deductPoints}</span>}</>}
    </div>
    <p className="finding-problem">{problem}</p>
    {data.reason && <p className="finding-detail">{data.reason}</p>}
    {suggestion && <div className="finding-suggestion">
      <strong><Lightbulb size={17} aria-hidden="true" />建议</strong>
      <p>{suggestion}</p>
    </div>}
    {data.evidence?.map((item, index) => <div className="evidence" key={index}>
      <span>{item.source === 'resume' ? '简历第 ' + item.pageNo + ' 页' : '补充信息'} · {item.text}</span>
      {item.source === 'resume' && <button type="button" className="icon-btn" aria-label={'定位第 ' + item.pageNo + ' 页的证据'} onClick={() => locate(finding.id + '-e' + index, item.pageNo)}><LocateFixed size={15} /></button>}
    </div>)}
    <FindingLocationControl finding={finding} selected={selected} locate={locate} clearLocation={clearLocation} />
  </article>
}

type Props = {
  events: Event[]; parsing: boolean; blocked: boolean
  run?: Run; snapshot?: Snapshot; stages: Partial<Record<Role, 'active' | 'done'>>; renders: number;
  connection?: string; fault?: string; message?: string; runs: Run[];
  selectRun: (id: string) => void; context: string; setContext: (value: string) => void;
  startReview: () => void; startDraft: () => void; reconnect: () => void;
  filter: ReviewFilter; setFilter: (value: ReviewFilter) => void;
  compare?: { baseline?: Scores; score?: Scores; action: ReactNode }; canDraft: boolean
} & FindingSelection

export function ReviewPanel(props: Props) {
  const {run, events, parsing, blocked, snapshot, stages, renders, connection, fault, message, runs, selectRun, context, setContext, startReview, startDraft, reconnect, selected, locate, clearLocation, filter, setFilter, compare, canDraft} = props
  const [showComparisonDetails, setShowComparisonDetails] = useState(false)
  const [editingRun, setEditingRun] = useState<string>()
  const compact = !!compare && run?.kind === 'review' && run.status === 'succeeded' && !showComparisonDetails
  const active = isRunning(run?.status)
  const showForm = !run || (!active && editingRun === run.id)
  const findings = snapshot?.findings ?? []
  const visible = filter === 'all' ? findings : findings.filter(item => item.agent === filter)
  const gates = visible.filter(item => item.payload.kind === 'gate')
  const other = visible.filter(item => item.payload.kind !== 'gate')
  function submit(event: FormEvent) {
    event.preventDefault()
    setEditingRun(undefined)
    startReview()
  }
  return <div className="review-side">
    <section className="review-controls" id="review-controls" aria-label="简历评审">
      {runs.length > 0 && <div className="review-history">
        <label className="history"><Clock3 size={16} aria-hidden="true" /><span>历史任务</span><select aria-label="历史任务" value={run?.id ?? ''} onChange={event => {
          setEditingRun(undefined)
          selectRun(event.target.value)
        }}>
          {!run && <option value="">选择任务</option>}
          {runs.map(item => <option key={item.id} value={item.id}>{item.kind === 'review' ? '评审' : '改稿'} · {timestamp(item.createdAt, true)}{item.id !== run?.id && ' · ' + statusLabel[item.status]}</option>)}
        </select></label>
        {run && <div className="review-history-actions">
          <StatusChip status={run.status} />
          {!active && <button type="button" className="btn btn-quiet review-disclosure" aria-expanded={showForm}
            aria-controls="review-request" onClick={() => setEditingRun(showForm ? undefined : run.id)}>
            <Sparkles size={16} aria-hidden="true" />{showForm ? '收起设置' : '重新评审'}<ChevronDown size={15} aria-hidden="true" />
          </button>}
        </div>}
      </div>}
      {message && <ErrorNote message={message} />}
      <form id="review-request" hidden={!showForm} onSubmit={submit}>
        <label className="visually-hidden" htmlFor="review-context">岗位 JD 或补充信息（选填）</label>
        <textarea id="review-context" rows={3} maxLength={12000} value={context} onChange={event => setContext(event.target.value)} placeholder="粘贴岗位 JD，或写下你的背景和想重点检查的地方。" />
        <button type="submit" className="btn btn-primary review-action" disabled={active || blocked}><Sparkles size={17} aria-hidden="true" />{parsing ? '解析完成后自动评审' : run ? '开始重新评审' : '开始评审'}</button>
      </form>
    </section>
    {compare && <section className="panel review-output compare-results">
      <div className="side-head"><h2>复评对比</h2></div>
      {compare.score ? <ScoreGrid scores={compare.score} baseline={compare.baseline} /> : <><p>使用原评审的补充信息，为改版计算同维度的分数。</p>{compare.baseline && <ScoreGrid scores={compare.baseline} />}</>}
      {compare.action}
      {compare.score && <button className="text-button comparison-details" type="button" aria-expanded={showComparisonDetails} onClick={() => setShowComparisonDetails(value => !value)}>{showComparisonDetails ? '收起评审详情' : '查看评审详情'}</button>}
    </section>}
    {run && !compact && <section className="panel review-output" aria-label="评审结果">
      <div className="side-head"><h2>{run.kind === 'revise' ? '改稿进度' : '评审结果'}</h2>{active && <Busy label={parsing ? '等待解析' : '运行中'} />}</div>
      {connection && <p className="connection" role="status">{connection}</p>}
      {fault && <div className="retry-line"><ErrorNote message={fault} /><button className="btn btn-quiet" onClick={reconnect}>重连进度</button></div>}
      {run.errorMessage && <ErrorNote message={run.errorMessage} />}
      {run.kind === 'review' && !compare && <ScoreGrid scores={run.scores} />}
      {active && <StageRows run={run} stages={stages} />}
      <RunTimeline key={run.id} events={events} active={active} />
      {run.kind === 'revise' && renders > 0 && active && <p className="render-state">已渲染 {renders} 次，正在检查实际页图。</p>}
      {run.kind === 'revise' && run.status === 'succeeded' && <p className="render-state"><CircleCheck size={16} />新版已保存到简历版本。</p>}
      {run.kind === 'review' && (findings.length > 0 || run.status === 'succeeded') && <>
        <div className="findings-filters" role="group" aria-label="意见筛选">
          {(['all', ...reviewRoles] as const).map(key => <button type="button" key={key} className={key === 'all' ? undefined : 'review-tone-' + key} aria-pressed={filter === key} onClick={() => setFilter(key)}>
            {key === 'all' ? '全部' : <><span className="review-swatch" aria-hidden="true" />{roleLabel[key]}</>}
          </button>)}
        </div>
        {gates.length > 0 && <div className="gate-label">硬门槛</div>}
        <div className="findings" aria-live="polite">
          {[...gates, ...other].map(item => <FindingCard key={item.id} finding={item} selected={selected} locate={locate} clearLocation={clearLocation} />)}
          {!visible.length && <p className="findings-empty">{run.status === 'succeeded' ? '这个维度没有需要展示的意见。' : '等待智能体提交意见。'}</p>}
        </div>
      </>}
      {canDraft && <button type="button" className="btn btn-subtle draft-action" onClick={startDraft}><FilePenLine size={17} />根据意见生成改版</button>}
    </section>}
  </div>
}
