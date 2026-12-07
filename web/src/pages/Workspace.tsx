import { useEffect, useRef, useState } from 'react'
import { ArrowLeft, Sparkles } from 'lucide-react'
import { Link, useParams, useSearchParams } from 'react-router-dom'
import { api, errorText } from '../api'
import { annotationsFor, Compare, Preview } from '../Preview'
import { ReviewPanel } from '../ReviewPanel'
import { Busy, ErrorNote } from '../ui'
import { Upload } from '../Upload'
import { useRun } from '../useRun'
import { WorkspaceControls } from '../WorkspaceControls'
import { isRunning, type Detail, type Role, type Run, type Snapshot, type Version } from '../types'

export function Workspace() {
  const { id } = useParams<{id: string}>()
  return id ? <WorkspaceDocument key={id} id={id} /> : null
}

function WorkspaceDocument({id}: {id: string}) {
  const [query, setQuery] = useSearchParams()
  const [detail, setDetail] = useState<Detail>()
  const [localRun, setLocalRun] = useState<Run>()
  const [selectedRun, setSelectedRun] = useState('')
  const [selected, setSelected] = useState('')
  const [page, setPage] = useState(1)
  const [filter, setFilter] = useState<Role | 'all'>('all')
  const [upload, setUpload] = useState(false)
  const [fault, setFault] = useState('')
  const [message, setMessage] = useState('')
  const [comparing, setComparing] = useState(false)
  const [comparePage, setComparePage] = useState(1)
  const [showAnnotations, setShowAnnotations] = useState(true)
  const [context, setContext] = useState('')
  const [contextTouched, setContextTouched] = useState(false)
  const newID = useRef('')
  const documentPane = useRef<HTMLElement>(null)
  const currentVersion = detail?.versions.find(item => item.id === query.get('v')) ?? detail?.versions[0]
  const runList = [...(localRun && !detail?.runs.some(item => item.id === localRun.id) ? [localRun] : []), ...(detail?.runs ?? [])]
  const runs = runList.filter(item => item.versionId === currentVersion?.id)
  const chosenRun = runs.find(item => item.id === selectedRun) ?? runs.find(item => isRunning(item.status)) ?? runs.find(item => item.kind === 'review')
  const sourceDraft = runList.find(item => item.kind === 'revise' && item.resultVersionId === currentVersion?.id)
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
      throw err
    })
  }
  useEffect(() => {
    const controller = new AbortController()
    void refresh(controller.signal).catch(() => {})
    return () => controller.abort()
  }, [id])
  function scrollToPreviewStart() {
    const pane = documentPane.current
    if (pane && pane.getBoundingClientRect().top < 0) pane.scrollIntoView({ block: 'start' })
  }
  function setVersion(versionId: string, showCompare = false) {
    setQuery({ v: versionId })
    setComparing(showCompare)
    setSelectedRun('')
    setPage(1)
    setComparePage(1)
    setSelected('')
    setFilter('all')
    setMessage('')
    setContextTouched(false)
    scrollToPreviewStart()
  }
  function settled(snapshot: Snapshot) {
    const autoCompare = snapshot.kind === 'revise' && snapshot.status === 'succeeded' && snapshot.resultVersionId
    void refresh().then(() => {
      if (autoCompare) setVersion(autoCompare, true)
    }).catch(() => {})
  }
  const progress = useRun(chosenRun, id, chosenRun?.id === newID.current, settled)
  const snapshot = progress.snapshot?.id === chosenRun?.id ? progress.snapshot : undefined
  const run = snapshot ?? chosenRun
  const defaultContext = runs.find(item => item.kind === 'review')?.reviewContext ?? contextFromBaseline
  const chosenContext = contextTouched ? context : defaultContext
  const findings = snapshot?.findings ?? []
  const annotations = annotationsFor(findings)
  const sameVersionReview = runList.find(item => item.versionId === currentVersion?.id && item.kind === 'review' &&
    item.status === 'succeeded' && (item.reviewContext ?? '') === contextFromBaseline)
  const comparisonScore = run?.kind === 'review' && run.status === 'succeeded' && (run.reviewContext ?? '') === contextFromBaseline
    ? run.scores : sameVersionReview?.scores

  function start(kind: 'review' | 'revise', override?: string) {
    if (!currentVersion || isRunning(run?.status)) return
    setMessage('')
    try {
      // crypto.randomUUID is restricted to secure contexts. getRandomValues also works on a LAN preview.
      const uuid = globalThis.crypto.randomUUID?.() ?? fallbackUUID()
      if (kind === 'review' && override !== undefined) { setContext(override); setContextTouched(true) }
      const record: Run = {
        id: uuid, kind, versionId: currentVersion.id, status: 'queued', lastEventSeq: 0,
        reviewContext: (override ?? chosenContext).trim(), createdAt: new Date().toISOString(),
        sourceReviewRunId: kind === 'revise' ? run?.id : undefined,
      }
      newID.current = uuid
      setLocalRun(record)
      setSelectedRun(uuid)
      setSelected('')
      setFilter('all')
    } catch (err) { setMessage(errorText(err)) }
  }

  function selectRun(runId: string) {
    setSelectedRun(runId)
    setSelected('')
    setFilter('all')
  }
  function locate(mark: string, pageNo?: number) {
    if (pageNo) setPage(pageNo)
    setComparing(false)
    setShowAnnotations(true)
    setSelected(mark)
    window.requestAnimationFrame(() => {
      const target = document.getElementById('annotation-' + mark)
      if (target) target.scrollIntoView({ block: 'center' })
      else documentPane.current?.scrollIntoView({ block: 'start' })
    })
  }
  function onMark(mark: string) {
    setFilter('all')
    setSelected(mark)
    window.requestAnimationFrame(() => {
      document.getElementById('finding-' + mark.split('-e', 1)[0])?.scrollIntoView({ behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth', block: 'nearest' })
    })
  }
  if (!detail || !currentVersion) return <main className="shell workspace">
    <div className="workspace-loading-nav"><Link className="btn workspace-back" to="/"><ArrowLeft size={20} aria-hidden="true" />返回我的简历</Link></div>
    <div className="panel loading-panel">{fault ? <><ErrorNote message={fault} /><button className="btn btn-quiet" onClick={() => void refresh().catch(() => {})}>重试</button></> : <Busy label="正在加载简历" />}</div>
  </main>
  const comparison = !!(parent && comparing)
  const currentPageCount = currentVersion.pages?.length ?? 0
  const pageCount = comparison ? Math.max(parent?.pages?.length ?? 0, currentPageCount) : currentPageCount
  const visiblePage = Math.min(comparison ? comparePage : page, Math.max(1, pageCount))
  return <main className="shell workspace">
    <div className="workspace-grid">
      <section className="panel document-pane" ref={documentPane} aria-label={comparison ? '版本对比' : '简历预览'}>
        {comparison && parent ? <Compare before={parent} after={currentVersion} page={visiblePage} /> :
          <Preview version={currentVersion} page={visiblePage} selected={selected} annotations={showAnnotations ? annotations : []} onSelect={onMark} />}
      </section>
      <aside className="workspace-sidebar" aria-label="简历操作与评审">
        <header className="workspace-head">
          <div className="workspace-nav">
            <Link className="btn workspace-back" to="/"><ArrowLeft size={20} aria-hidden="true" />返回我的简历</Link>
            <a href="#review-controls" className="btn btn-quiet mobile-review"><Sparkles size={16} />评审</a>
          </div>
          <h1>{detail.title}</h1>
          {fault && <ErrorNote message={fault} />}
        </header>
        <WorkspaceControls versions={detail.versions} current={currentVersion} parent={parent}
          comparing={comparison} page={visiblePage} pageCount={pageCount} hasAnnotations={annotations.length > 0}
          showAnnotations={showAnnotations} onToggleAnnotations={() => setShowAnnotations(value => !value)}
          onVersion={setVersion} onUpload={() => setUpload(true)}
          onCompare={value => {
            if (value === comparison) return
            if (value) setComparePage(1)
            setComparing(value)
            scrollToPreviewStart()
          }}
          onPage={value => {
            if (comparison) setComparePage(value)
            else setPage(value)
            scrollToPreviewStart()
          }}
        />
        <ReviewPanel run={run} snapshot={snapshot} stages={progress.stages} renders={progress.renders} connection={progress.connection} fault={progress.fault} message={message}
          runs={runs} selectRun={selectRun} context={chosenContext} setContext={value => {setContextTouched(true); setContext(value)}}
          startReview={() => void start('review')} startDraft={() => void start('revise')} reconnect={progress.reconnect}
          selected={selected} locate={locate} filter={filter} setFilter={setFilter}
          canDraft={run?.kind === 'review' && run.status === 'succeeded'}
          compare={comparison && baseline ? { baseline: baseline.scores, score: comparisonScore,
            action: !comparisonScore && <button className="btn btn-subtle draft-action" disabled={isRunning(run?.status)} onClick={() => void start('review', contextFromBaseline)}>按原条件复评</button> } : undefined}
        />
      </aside>
    </div>
    {upload && <Upload documentId={id} parent={currentVersion} close={() => setUpload(false)} done={item => {
      const version = item as Version
      setUpload(false)
      setDetail(old => old ? { ...old, versions: [version, ...old.versions] } : old)
      setVersion(version.id)
      void refresh().catch(() => {})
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
