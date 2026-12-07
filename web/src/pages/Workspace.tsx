import { useEffect, useRef, useState } from 'react'
import { ArrowLeft, Columns2, Download, FileSearch, FileUp, GitBranch, ScanLine, Sparkles } from 'lucide-react'
import { Link, useParams, useSearchParams } from 'react-router-dom'
import { api, errorText, fileURL } from '../api'
import { annotationsFor, Compare, Preview } from '../Preview'
import { ReviewPanel } from '../ReviewPanel'
import { Busy, ErrorNote } from '../ui'
import { Upload } from '../Upload'
import { useRun } from '../useRun'
import { isRunning, vlabel, type Detail, type Role, type Run, type Snapshot, type Version } from '../types'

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
  const [showAnnotations, setShowAnnotations] = useState(true)
  const [context, setContext] = useState('')
  const [contextTouched, setContextTouched] = useState(false)
  const newID = useRef('')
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
  function setVersion(versionId: string, showCompare = false) {
    setQuery({ v: versionId })
    setComparing(showCompare)
    setSelectedRun('')
    setPage(1)
    setSelected('')
    setFilter('all')
    setMessage('')
    setContextTouched(false)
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
  }
  function onMark(mark: string) {
    setFilter('all')
    setSelected(mark)
    window.requestAnimationFrame(() => {
      document.getElementById('finding-' + mark.split('-e', 1)[0])?.scrollIntoView({ behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth', block: 'nearest' })
    })
  }
  if (!detail || !currentVersion) return <main className="shell"><Link className="back-link" to="/"><ArrowLeft size={16} />我的简历</Link>
    <div className="panel loading-panel">{fault ? <><ErrorNote message={fault} /><button className="btn btn-quiet" onClick={() => void refresh().catch(() => {})}>重试</button></> : <Busy label="正在加载简历" />}</div>
  </main>
  const comparison = !!(parent && comparing)
  return <main className="shell workspace">
    <header className="workspace-head">
      <div className="workspace-nav">
        <Link className="back-link" to="/"><ArrowLeft size={16} />我的简历</Link>
        <a href="#review-controls" className="btn btn-quiet mobile-review"><Sparkles size={16} />评审</a>
      </div>
      <h1>{detail.title}</h1>
    </header>
    {fault && <ErrorNote message={fault} />}
    <div className="workspace-grid">
      <section className="panel document-pane" aria-label={comparison ? '版本对比' : '简历预览'}>
        <div className="preview-toolbar">
          <div className="version-tools">
            <label className="version-picker">
              <GitBranch size={16} aria-hidden="true" />
              <select aria-label="选择简历版本" value={currentVersion.id} onChange={event => setVersion(event.target.value)}>
                {detail.versions.map(item => <option value={item.id} key={item.id}>
                  {vlabel(item)}（{item.source === 'ai' ? 'AI 改稿' : item.parentVersionId ? '上传版本' : '原始版本'}）
                </option>)}
              </select>
            </label>
            <button className="btn btn-quiet preview-upload" type="button" onClick={() => setUpload(true)}><FileUp size={16} aria-hidden="true" />上传新版本</button>
          </div>
          <div className="preview-tools">
            {parent && <div className="view-switch" role="group" aria-label="预览方式">
              <button type="button" aria-pressed={!comparison} onClick={() => setComparing(false)}><FileSearch size={15} aria-hidden="true" />预览</button>
              <button type="button" aria-pressed={comparison} onClick={() => setComparing(true)}><Columns2 size={15} aria-hidden="true" />对比 {vlabel(parent)}</button>
            </div>}
            {!comparison && <div className="toolbar-actions">
              {annotations.length > 0 && <button className="icon-btn mark-switch" type="button" aria-label="显示标注" title="显示或隐藏标注" aria-pressed={showAnnotations} onClick={() => setShowAnnotations(value => !value)}><ScanLine size={17} aria-hidden="true" /></button>}
              <a className="icon-btn" aria-label="下载当前版本 PDF" title="下载 PDF" href={fileURL(currentVersion.id, undefined, true)}><Download size={17} aria-hidden="true" /></a>
            </div>}
          </div>
        </div>
        {comparison && parent ? <Compare before={parent} after={currentVersion} /> :
          <Preview version={currentVersion} page={page} selected={selected} annotations={annotations} showAnnotations={showAnnotations} onPage={setPage} onSelect={onMark} />}
      </section>
      <ReviewPanel run={run} snapshot={snapshot} stages={progress.stages} renders={progress.renders} connection={progress.connection} fault={progress.fault} message={message}
        runs={runs} selectRun={selectRun} context={chosenContext} setContext={value => {setContextTouched(true); setContext(value)}}
        startReview={() => void start('review')} startDraft={() => void start('revise')} reconnect={progress.reconnect}
        selected={selected} locate={locate} filter={filter} setFilter={setFilter}
        canDraft={run?.kind === 'review' && run.status === 'succeeded'}
        compare={comparison && baseline ? { baseline: baseline.scores, score: comparisonScore,
          action: !comparisonScore && <button className="btn btn-subtle draft-action" disabled={isRunning(run?.status)} onClick={() => void start('review', contextFromBaseline)}>按原条件复评</button> } : undefined}
      />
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
