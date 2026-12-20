import { Fragment, useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react'
import { Columns2, Download, FileSearch } from 'lucide-react'
import { AnnotationPopover } from './AnnotationPopover'
import { groupAnnotations, type Annotation } from './annotations'
import { fileURL } from './api'
import { Blank } from './ui'
import { roleLabel, vlabel, type Box, type Page, type ReviewFilter, type ReviewRole, type Version } from './types'

function DownloadResume({version, showVersion}: {version: Version; showVersion: boolean}) {
  const upload = version.source === 'upload'
  const pdf = !/\.(png|jpe?g|pdf)$/i.test(version.originalName ?? '')
  return <details className="download-menu">
    <summary className="btn btn-quiet document-download"><Download size={16}/>下载{showVersion && ' ' + vlabel(version)}</summary>
    <div onClick={event => event.currentTarget.closest('details')?.removeAttribute('open')}>
      {upload && <a href={fileURL(version.id, undefined, 'original')}>原件 · {version.originalName}</a>}
      {pdf && <a href={fileURL(version.id, undefined, 'pdf')}>PDF 文档</a>}
      {!upload && <a href={fileURL(version.id, undefined, 'html')}>HTML 网页</a>}
      {version.pages?.map(p => <a key={p.pageNo} href={fileURL(version.id, p.pageNo, 'png')}>PNG · 第 {p.pageNo} 页</a>)}
    </div>
  </details>
}

export function PreviewToolbar({version, parent, comparing, onCompare, annotationRoles, filter, onFilter}: {
  version: Version; parent?: Version; comparing: boolean; onCompare: (comparing: boolean) => void;
  annotationRoles: ReviewRole[]; filter: ReviewFilter; onFilter: (value: ReviewFilter) => void;
}) {
  return <div className="preview-toolbar">
    {comparing && parent && <DownloadResume version={parent} showVersion />}
    <DownloadResume version={version} showVersion={comparing} />
    {parent && <div className="view-switch" role="group" aria-label="预览方式">
      <button type="button" aria-pressed={!comparing} onClick={() => onCompare(false)}><FileSearch size={16} aria-hidden="true" />预览</button>
      <button type="button" aria-pressed={comparing} onClick={() => onCompare(true)}><Columns2 size={16} aria-hidden="true" />对比 {vlabel(parent)}</button>
    </div>}
    {annotationRoles.length > 0 && <div className="annotation-filters" role="group" aria-label="标注类别">
      {annotationRoles.map(role => <button key={role} type="button" className={'review-tone-' + role}
        aria-pressed={filter === role} onClick={() => onFilter(filter === role ? 'all' : role)}>
        <span className="review-swatch" aria-hidden="true" />{roleLabel[role]}
      </button>)}
    </div>}
  </div>
}

function PageImage({version, page, id, eager, children}: {
  version: Version; page: Page; id?: string; eager: boolean; children?: ReactNode;
}) {
  const [failed, setFailed] = useState(false)
  const [retry, setRetry] = useState(0)
  const url = fileURL(version.id, page.pageNo) + (page.ocrStatus === 'succeeded' ? '&parsed=1' : '')
  return <div id={id} className="paper" style={{ aspectRatio: page.width + '/' + page.height }}>
    {failed ? <Blank title="预览暂不可用" action={<button type="button" className="btn btn-quiet" onClick={() => {
      setFailed(false)
      setRetry(value => value + 1)
    }}>重试</button>} /> : <>
      <img src={retry ? url + '&retry=' + retry : url} alt={vlabel(version) + ' 简历第 ' + page.pageNo + ' 页'}
        width={page.width} height={page.height} loading={eager ? 'eager' : 'lazy'} decoding="async" onError={() => setFailed(true)} />
      {children}
    </>}
  </div>
}

export function Preview({version, selected, annotations, onSelect}: {
  version: Version; selected: string; annotations: Annotation[]; onSelect: (mark: Annotation) => void;
}) {
  const pages = [...(version.pages ?? [])].sort((left, right) => left.pageNo - right.pageNo)
  const groups = useMemo(() => groupAnnotations(annotations), [annotations])
  const [opened, setOpened] = useState<{id: string; pageNo: number; anchor: HTMLButtonElement; touch: boolean}>()
  const closeTimer = useRef<number | undefined>(undefined)
  const pointerType = useRef('')
  const tooltipId = useId()
  const openGroup = opened && groups.get(opened.pageNo)?.find(group => group.frame.id === opened.id)

  function hold() {
    window.clearTimeout(closeTimer.current)
  }
  function release() {
    hold()
    if (!opened?.touch && !opened?.anchor.matches(':focus-visible')) {
      closeTimer.current = window.setTimeout(() => setOpened(undefined), 230)
    }
  }
  function show(mark: Annotation, anchor: HTMLButtonElement, touch = false) {
    hold()
    setOpened({id: mark.id, pageNo: mark.pageNo, anchor, touch})
  }
  useEffect(() => () => window.clearTimeout(closeTimer.current), [])
  useEffect(() => {
    if (!opened) return
    function close() {
      window.clearTimeout(closeTimer.current)
      setOpened(undefined)
    }
    function insidePopover(target: EventTarget | null) {
      return target instanceof Element && target.closest('.annotation-popover')
    }
    function onScroll(event: Event) {
      if (!insidePopover(event.target)) close()
    }
    function onPointerDown(event: PointerEvent) {
      if (event.target instanceof Node && !opened?.anchor.contains(event.target) && !insidePopover(event.target)) close()
    }
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') close()
    }
    window.addEventListener('resize', close)
    window.addEventListener('scroll', onScroll, true)
    document.addEventListener('pointerdown', onPointerDown)
    document.addEventListener('keydown', onKeyDown)
    return () => {
      window.removeEventListener('resize', close)
      window.removeEventListener('scroll', onScroll, true)
      document.removeEventListener('pointerdown', onPointerDown)
      document.removeEventListener('keydown', onKeyDown)
    }
  }, [opened])

  return <>
    {pages.length === 0 && <Blank title="预览暂不可用" />}
    {pages.map((page, index) => <PageImage key={version.id + '/' + page.pageNo} version={version} page={page}
      id={'resume-page-' + page.pageNo} eager={index === 0}>
      {groups.get(page.pageNo)?.map(({frame, marks}) => {
        const chosen = marks.find(mark => mark.id === selected)
        const previewed = openGroup?.frame.id === frame.id
        const findingCount = new Set(marks.map(mark => mark.findingId)).size
        return <Fragment key={frame.id}>
          <button type="button" id={'annotation-' + frame.id}
            className={'annotation mark-' + (chosen ?? frame).style + (chosen ? ' selected' : '') +
              (previewed ? ' previewed' : '')}
            style={boxStyle(frame.box)}
            aria-label={findingCount > 1 ? '此处有 ' + findingCount + ' 条评审意见' : '定位意见：' + frame.text}
            aria-describedby={previewed ? tooltipId : undefined}
            onPointerEnter={event => {
              if (event.pointerType === 'mouse' || event.pointerType === 'pen') show(frame, event.currentTarget)
            }}
            onPointerLeave={release}
            onPointerDown={event => {pointerType.current = event.pointerType}}
            onFocus={event => {
              if (pointerType.current !== 'touch' && event.currentTarget.matches(':focus-visible')) show(frame, event.currentTarget)
            }}
            onBlur={() => {
              hold()
              setOpened(undefined)
            }}
            onClick={event => {
              const touch = pointerType.current === 'touch' && event.detail > 0
              pointerType.current = ''
              if (!touch) {
                onSelect(chosen ?? frame)
              } else if (previewed) {
                setOpened(undefined)
              } else {
                show(frame, event.currentTarget, true)
              }
            }}>
            <Outline frame={frame.box} mark={chosen ?? frame} />
          </button>
          {marks.slice(1).map(mark => <span key={mark.id} id={'annotation-' + mark.id} className="annotation-target"
            style={boxStyle(mark.box)} aria-hidden="true" />)}
        </Fragment>
      })}
    </PageImage>)}
    {opened && openGroup && <AnnotationPopover id={tooltipId} group={openGroup} anchor={opened.anchor} hold={hold} release={release} />}
  </>
}

function boxStyle(box: Box) {
  return {left: box.x * 100 + '%', top: box.y * 100 + '%', width: box.width * 100 + '%', height: box.height * 100 + '%'}
}

function Outline({frame, mark}: {frame: Box; mark: Annotation}) {
  const {x, y, width, height} = mark.box
  const vertices = mark.quad ?? [[x, y], [x + width, y], [x + width, y + height], [x, y + height]]
  const points = vertices.map(([px, py]) => (px - frame.x) / frame.width + ',' + (py - frame.y) / frame.height)
  return <svg aria-hidden="true" viewBox="0 0 1 1" preserveAspectRatio="none">
    <polygon points={points.join(' ')} vectorEffect="non-scaling-stroke" />
  </svg>
}

export function Compare({before, after}: {before: Version; after: Version}) {
  const versions = [before, after].map(version => ({
    version, pages: new Map(version.pages?.map(page => [page.pageNo, page])),
  }))
  const pageNumbers = [...new Set(versions.flatMap(({pages}) => [...pages.keys()]))].sort((left, right) => left - right)
  return <div className="compare-columns">
    {versions.map(({version}, index) => <div className="compare-label" key={version.id}>
      <span><strong>{vlabel(version)}</strong> {index === 0 ? '原版' : '改版'}</span>
    </div>)}
    {pageNumbers.map((pageNo, index) => <Fragment key={pageNo}>
      {versions.map(({version, pages}) => {
        const page = pages.get(pageNo)
        return <div className="compare-cell" key={version.id}>
          {page ? <PageImage version={version} page={page} eager={index === 0} /> :
            <p className="compare-missing">此版本无对应页</p>}
        </div>
      })}
    </Fragment>)}
    {pageNumbers.length === 0 && <div className="compare-empty"><Blank title="预览暂不可用" /></div>}
  </div>
}
