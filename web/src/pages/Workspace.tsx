import { useEffect, useRef, useState } from 'react'
import { ArrowLeft, Sparkles } from 'lucide-react'
import { Link, useParams } from 'react-router-dom'
import { api, errorText, json } from '../api'
import type { Annotation } from '../annotations'
import { Compare, Preview, PreviewToolbar } from '../Preview'
import { TeamPanel, useTeam } from '../TeamPanel'
import { Busy, ErrorNote } from '../ui'
import { Upload } from '../Upload'
import { WorkspaceControls } from '../WorkspaceControls'
import { isRunning, reviewRoles, type Detail, type Page, type ReviewFilter, type Version } from '../types'

export function Workspace() {
  const { id } = useParams<{id: string}>()
  return id ? <WorkspaceDocument key={id} id={id} /> : null
}

function WorkspaceDocument({id}: {id: string}) {
  const [detail, setDetail] = useState<Detail>()
  const [selected, setSelected] = useState('')
  const [filter, setFilter] = useState<ReviewFilter>('all')
  const [upload, setUpload] = useState(false)
  const [retrying, setRetrying] = useState(false)
  const [fault, setFault] = useState('')
  const [comparing, setComparing] = useState(false)
  const [showAnnotations, setShowAnnotations] = useState(true)
  const documentPane = useRef<HTMLDivElement>(null)
  const currentVersion = detail?.versions.find(item => item.id === detail.currentVersionId) ?? detail?.versions[0]
  const team = useTeam(currentVersion?.id)
  const pages = currentVersion?.pages ?? []
  const parsing = pages.some(page => isRunning(page.ocrStatus))
  const failedPages = pages.filter(page => page.ocrStatus === 'failed').map(page => page.pageNo)
  const parent = detail?.versions.find(item => item.id === currentVersion?.parentVersionId)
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
    setSelected('')
    setFilter('all')
    scrollToPreviewStart()
  }
  async function selectVersion(versionId: string) {
    try {
      await api('/versions/' + versionId + '/selection', {method: 'PUT'})
      setVersion(versionId)
    } catch (error) { setFault(errorText(error)) }
  }
  const annotations = team.annotations
  const annotatedRoles = new Set(annotations.map(mark => mark.style))
  const visibleAnnotations = filter === 'all' ? annotations : annotations.filter(mark => mark.style === filter)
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
      document.getElementById('finding-' + mark.annotationId)?.scrollIntoView({ behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth', block: 'nearest' })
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
      <aside className="workspace-sidebar" aria-label="简历与团队对话">
        <header className="workspace-head">
          <div className="workspace-nav">
            <Link className="btn workspace-back" to="/"><ArrowLeft size={20} aria-hidden="true" />返回我的简历</Link>
            <a href="#team-controls" className="btn btn-quiet mobile-review"><Sparkles size={16} />对话</a>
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
        <TeamPanel key={currentVersion.id} id={currentVersion.id} state={team.state} offline={team.offline}
          selected={selected} locate={locate} saved={id => void refresh().then(data => { if (data?.currentVersionId === id) setVersion(id, true) })} />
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
