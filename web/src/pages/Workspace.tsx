import { useEffect, useRef, useState } from 'react'
import { ArrowLeft, Sparkles } from 'lucide-react'
import { Link, useParams } from 'react-router-dom'
import { api, errorText, json } from '../api'
import { annotationsFor, type Annotation } from '../annotations'
import { Compare, Preview, PreviewToolbar } from '../Preview'
import { TeamPanel, useTeam } from '../TeamPanel'
import { ReviewPanel } from '../ReviewPanel'
import { Busy, ErrorNote } from '../ui'
import { Upload } from '../Upload'
import { useRun } from '../useRun'
import { WorkspaceControls } from '../WorkspaceControls'
import { isRunning, reviewRoles, type Detail, type Page, type ReviewFilter, type Run, type Snapshot, type Version } from '../types'

export function Workspace() {
  const { id } = useParams<{id: string}>()
  return id ? <WorkspaceDocument key={id} id={id} /> : null
}

function WorkspaceDocument({id}: {id: string}) {
  const [detail, setDetail] = useState<Detail>()
  const [localRun, setLocalRun] = useState<Run>()
  const [selectedRun, setSelectedRun] = useState('')
  const [selected, setSelected] = useState('')
  const [filter, setFilter] = useState<ReviewFilter>('all')
  const [upload, setUpload] = useState(false)
  const [retrying, setRetrying] = useState(false)
  const [fault, setFault] = useState('')
  const [message, setMessage] = useState('')
  const [comparing, setComparing] = useState(false)
  const [showAnnotations, setShowAnnotations] = useState(true)
  const [context, setContext] = useState('')
  const [contextTouched, setContextTouched] = useState(false)
  const documentPane = useRef<HTMLDivElement>(null)
  const currentVersion = detail?.versions.find(item => item.id === detail.currentVersionId) ?? detail?.versions[0]
  const inTeam = currentVersion && currentVersion.id === detail?.teamVersionId
  const team = useTeam(inTeam ? currentVersion.id : undefined)
  const runList = [...(localRun && !detail?.runs.some(item => item.id === localRun.id) ? [localRun] : []), ...(detail?.runs ?? [])]
  const runs = runList.filter(item => item.versionId === currentVersion?.id || item.resultVersionId === currentVersion?.id)
  const pages = currentVersion?.pages ?? []
  const parsing = pages.some(page => isRunning(page.ocrStatus))
  const failedPages = pages.filter(page => page.ocrStatus === 'failed').map(page => page.pageNo)
  const chosenRun = runs.find(item => item.id === selectedRun) ?? runs.find(item => isRunning(item.status)) ?? runs.find(item => item.kind === 'review') ?? runs[0]
  const sourceDraft = runs.find(item => item.resultVersionId === currentVersion?.id)
  const parent = detail?.versions.find(item => item.id === currentVersion?.parentVersionId)
  const baseline = runList.find(item => item.id === sourceDraft?.sourceReviewRunId)
    ?? runList.find(item => item.versionId === parent?.id && item.kind === 'review' && item.status === 'succeeded')
  const contextFromBaseline = baseline?.reviewContext ?? ''
  function refresh(signal?: AbortSignal) {
    setFault('')
    return api<Detail>('/documents/' + id, { signal }).then(data => {
      if (!signal?.aborted) setDetail(data)
      return data
    }).catch((err: unknown) => {
      if (!signal?.aborted) setFault(errorText(err))
    })
  }
  useEffect(() => {
    const controller = new AbortController()
    void refresh(controller.signal)
    return () => controller.abort()
  }, [id])
  const versionId = currentVersion?.id
  function setPages(id: string, pages: Page[]) {
    setDetail(old => old && {
      ...old, versions: old.versions.map(item => item.id === id ? { ...item, pages } : item),
    })
  }
  const [disconnected, setDisconnected] = useState(false)
  useEffect(() => {
    setDisconnected(false)
    if (!parsing || !versionId) return
    const stream = new EventSource('/api/versions/' + versionId + '/ocr')
    stream.onmessage = event => {
      const next: Page[] = JSON.parse(event.data)
      setDisconnected(false)
      setPages(versionId, next)
      if (!next.some(page => isRunning(page.ocrStatus))) stream.close()
    }
    stream.onerror = () => setDisconnected(true)
    return () => stream.close()
  }, [versionId, parsing])
  async function retryOCR() {
    if (!currentVersion) return
    setRetrying(true)
    setFault('')
    try {
      await api('/versions/' + currentVersion.id + '/ocr', { method: 'POST' })
      await refresh()
    } catch (err) {
      setFault(errorText(err))
    } finally {
      setRetrying(false)
    }
  }
  async function rename(version: Version, name: string) {
    await api('/versions/' + version.id, json('PATCH', {name}))
    setDetail(old => old && {
      ...old, versions: old.versions.map(item => item.id === version.id ? {...item, name} : item),
    })
  }
  function scrollToPreviewStart() {
    const pane = documentPane.current
    if (!pane) return
    pane.scrollTop = 0
    if (pane.getBoundingClientRect().top < 0) pane.scrollIntoView({ block: 'start' })
  }
  function setVersion(versionId: string, showCompare = false) {
    setDetail(old => old && {...old, currentVersionId: versionId})
    setComparing(showCompare)
    setSelectedRun('')
    setSelected('')
    setFilter('all')
    setMessage('')
    setContextTouched(false)
    scrollToPreviewStart()
  }
  async function selectVersion(versionId: string) {
    try {
      await api('/versions/' + versionId + '/selection', {method: 'PUT'})
      setVersion(versionId)
    } catch (error) { setFault(errorText(error)) }
  }
  function settled(snapshot: Snapshot) {
    const autoCompare = snapshot.kind === 'revise' && snapshot.status === 'succeeded' && snapshot.resultVersionId
    void refresh().then(data => {
      if (!data) return
      setLocalRun(undefined)
      if (autoCompare && data.currentVersionId === autoCompare) setVersion(autoCompare, true)
    })
  }
  const progress = useRun(inTeam ? undefined : chosenRun, id, chosenRun === localRun, settled)
  const snapshot = progress.snapshot
  const run = snapshot ?? chosenRun
  const defaultContext = chosenRun?.reviewContext ?? contextFromBaseline
  const chosenContext = contextTouched ? context : defaultContext
  const findings = inTeam ? team.findings : snapshot?.findings ?? []
  const annotations = annotationsFor(findings)
  const annotatedRoles = new Set(annotations.map(mark => mark.style))
  const visibleAnnotations = filter === 'all' ? annotations : annotations.filter(mark => mark.style === filter)
  const sameVersionReview = runList.find(item => item.versionId === currentVersion?.id && item.kind === 'review' &&
    item.status === 'succeeded' && (item.reviewContext ?? '') === contextFromBaseline)
  const comparisonScore = run?.kind === 'review' && run.status === 'succeeded' && (run.reviewContext ?? '') === contextFromBaseline
    ? run.scores : sameVersionReview?.scores

  function start(kind: 'review' | 'revise', override?: string) {
    if (!currentVersion || isRunning(run?.status)) return
    setMessage('')
    try {
      const uuid = globalThis.crypto.randomUUID?.() ?? fallbackUUID()
      if (kind === 'review' && override !== undefined) { setContext(override); setContextTouched(true) }
      const record: Run = {
        id: uuid, kind, versionId: currentVersion.id, status: 'queued', lastEventSeq: 0,
        reviewContext: (override ?? chosenContext).trim(), createdAt: new Date().toISOString(),
        sourceReviewRunId: kind === 'revise' ? run?.id : undefined,
      }
      setLocalRun(record)
      setSelectedRun(uuid)
      setSelected('')
      setFilter('all')
    } catch (err) { setMessage(errorText(err)) }
  }

  function selectRun(runId: string) {
    setSelectedRun(runId)
    setContextTouched(false)
    setSelected('')
    setFilter('all')
  }
  function changeFilter(value: ReviewFilter) {
    setFilter(value)
    setSelected('')
  }
  function locate(mark: string, pageNo?: number) {
    setComparing(false)
    setShowAnnotations(true)
    setSelected(mark)
    window.requestAnimationFrame(() => {
      const target = document.getElementById('annotation-' + mark)
      if (target) target.scrollIntoView({ block: 'center' })
      else {
        const page = pageNo === undefined ? null : document.getElementById('resume-page-' + pageNo)
        if (page) page.scrollIntoView({ block: 'start' })
        else scrollToPreviewStart()
      }
    })
  }
  function onMark(mark: Annotation) {
    setSelected(mark.id)
    window.requestAnimationFrame(() => {
      document.getElementById('finding-' + mark.findingId)?.scrollIntoView({ behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth', block: 'nearest' })
    })
  }
  if (!detail || !currentVersion) return <main className="shell workspace">
    <div className="workspace-loading-nav"><Link className="btn workspace-back" to="/"><ArrowLeft size={20} aria-hidden="true" />返回我的简历</Link></div>
    <div className="panel loading-panel">{fault ? <><ErrorNote message={fault} /><button className="btn btn-quiet" onClick={() => void refresh()}>重试</button></> : <Busy label="正在加载简历" />}</div>
  </main>
  const comparison = !!(parent && comparing)
  return <main className="shell workspace">
    <div className="workspace-grid">
      <section className="panel document-pane" aria-label={comparison ? '版本对比' : '简历预览'}>
        <PreviewToolbar version={currentVersion} parent={parent} comparing={comparison}
          annotationRoles={showAnnotations && !comparison ? reviewRoles.filter(role => annotatedRoles.has(role)) : []}
          filter={filter} onFilter={changeFilter} onCompare={value => {
          if (value === comparison) return
          setComparing(value)
          scrollToPreviewStart()
        }} />
        <div key={currentVersion.id + '/' + (comparison ? 'compare' : 'preview')} className="document-scroll"
          ref={documentPane} tabIndex={0} role="region" aria-label="简历阅读区">
          {comparison && parent ? <Compare before={parent} after={currentVersion} /> :
            <Preview version={currentVersion} selected={selected} annotations={showAnnotations ? visibleAnnotations : []} onSelect={onMark} />}
        </div>
      </section>
      <aside className="workspace-sidebar" aria-label="简历操作与评审">
        <header className="workspace-head">
          <div className="workspace-nav">
            <Link className="btn workspace-back" to="/"><ArrowLeft size={20} aria-hidden="true" />返回我的简历</Link>
            <a href="#review-controls" className="btn btn-quiet mobile-review"><Sparkles size={16} />{inTeam ? '对话' : '评审'}</a>
          </div>
          <h1>{detail.title}</h1>
          {fault && <div className="retry-line"><ErrorNote message={fault} /><button className="btn btn-quiet" onClick={() => void refresh()}>刷新</button></div>}
        </header>
        {disconnected && <ErrorNote message="解析进度连接中断，正在重连…" />}
        <WorkspaceControls onRename={rename} versions={detail.versions} current={currentVersion}
          hasAnnotations={!comparison && annotations.length > 0}
          showAnnotations={showAnnotations} onToggleAnnotations={() => setShowAnnotations(value => !value)}
          onVersion={selectVersion} onUpload={() => setUpload(true)}
          failedPages={failedPages} parsing={parsing} onRetry={retryOCR} retrying={retrying}
        />
        {inTeam ? <TeamPanel key={currentVersion.id} id={currentVersion.id} state={team.state} offline={team.offline}
          selected={selected} locate={locate} saved={id => void refresh().then(data => { if (data?.currentVersionId === id) setVersion(id, true) })} /> :
        <ReviewPanel run={run} events={progress.events} parsing={parsing} blocked={failedPages.length > 0} snapshot={snapshot} text={progress.text} renders={progress.renders} connection={progress.connection} fault={progress.fault} message={message}
          runs={runs} selectRun={selectRun} context={chosenContext} setContext={value => {setContextTouched(true); setContext(value)}}
          startReview={() => void start('review')} startDraft={() => void start('revise')} reconnect={progress.reconnect}
          selected={selected} locate={locate} clearLocation={() => setSelected('')} filter={filter} setFilter={changeFilter}
          canDraft={run?.kind === 'review' && run.status === 'succeeded'}
          compare={comparison && baseline ? { baseline: baseline.scores, score: comparisonScore,
            action: !comparisonScore && <button className="btn btn-subtle draft-action" disabled={isRunning(run?.status) || failedPages.length > 0} onClick={() => void start('review', contextFromBaseline)}>按原条件复评</button> } : undefined}
        />}
      </aside>
    </div>
    {upload && <Upload documentId={id} parent={currentVersion} close={() => setUpload(false)} done={item => {
      const version = item as Version
      setUpload(false)
      setDetail(old => old ? { ...old, versions: [version, ...old.versions] } : old)
      setVersion(version.id)
      void refresh()
    }} />}
  </main>
}

function fallbackUUID() {
  const bytes = globalThis.crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64
  bytes[8] = (bytes[8] & 63) | 128
  const hex = Array.from(bytes, item => item.toString(16).padStart(2, '0')).join('')
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-')
}
