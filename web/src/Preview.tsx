import { useEffect, useRef, useState } from 'react'
import { ChevronLeft, ChevronRight, Download } from 'lucide-react'
import { fileURL } from './api'
import { Blank } from './ui'
import { vlabel, type Box, type Finding, type Version } from './types'

export type Annotation = { id: string; pageNo: number; box: Box; style: 'layout' | 'content' | 'job'; text: string }

export function annotationsFor(findings: Finding[]): Annotation[] {
  return findings.flatMap(finding => {
    const data = finding.payload
    if (data.bbox && data.pageNo) return [{
      id: finding.id, pageNo: data.pageNo, box: data.bbox, style: finding.agent, text: data.problem ?? '',
    }]
    return (data.evidence ?? []).flatMap((item, index) => item.bbox && item.pageNo ? [{
      id: finding.id + '-e' + index, pageNo: item.pageNo, box: item.bbox, style: finding.agent, text: item.text,
    }] : [])
  })
}

function PageControls({page, count, onPage}: {page: number; count: number; onPage: (page: number) => void}) {
  if (!count) return null
  return <div className="preview-footer">
    <div className="page-controls" role="group" aria-label="简历分页">
      {count > 1 && <button type="button" className="icon-btn" aria-label="上一页" disabled={page <= 1} onClick={() => onPage(page - 1)}><ChevronLeft size={17} aria-hidden="true" /></button>}
      <span aria-live="polite">第 {page} 页，共 {count} 页</span>
      {count > 1 && <button type="button" className="icon-btn" aria-label="下一页" disabled={page >= count} onClick={() => onPage(page + 1)}><ChevronRight size={17} aria-hidden="true" /></button>}
    </div>
  </div>
}

export function Preview({version, page, selected, annotations, showAnnotations, onPage, onSelect}: {
  version: Version; page: number; selected: string; annotations: Annotation[]; showAnnotations: boolean;
  onPage: (page: number) => void; onSelect: (id: string) => void
}) {
  const canvas = useRef<HTMLDivElement>(null)
  const activeMark = useRef<HTMLButtonElement>(null)
  const [failedImage, setFailedImage] = useState(false)
  const [reloadImage, setReloadImage] = useState(0)
  const count = version.pages?.length ?? 0
  const current = version.pages?.find(item => item.pageNo === page)
  useEffect(() => setFailedImage(false), [version.id, page, reloadImage])
  const marks = showAnnotations ? annotations.filter(item => item.pageNo === page) : []
  useEffect(() => {
    if (canvas.current) canvas.current.scrollTop = 0
  }, [page, version.id])
  useEffect(() => {
    const view = canvas.current
    const mark = activeMark.current
    if (!selected || !showAnnotations || !view || !mark) return
    const bounds = view.getBoundingClientRect()
    const region = mark.getBoundingClientRect()
    const behavior = window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth'
    if (region.top < bounds.top || region.bottom > bounds.bottom) {
      view.scrollTo({ top: view.scrollTop + region.top - bounds.top - (view.clientHeight - region.height) / 2, behavior })
    }
    if (bounds.bottom < 0 || bounds.top >= window.innerHeight) view.scrollIntoView({ block: 'center', behavior })
  }, [selected, showAnnotations, page])
  return <>
    <div className="paper-canvas" ref={canvas}>
      {current && !failedImage ? <div className="paper" style={{ aspectRatio: current.width + '/' + current.height }}>
        <img key={version.id + '/' + page + '/' + reloadImage} src={fileURL(version.id, page) + (reloadImage ? '&retry=' + reloadImage : '')} alt={vlabel(version) + ' 简历第 ' + page + ' 页'} onError={() => setFailedImage(true)} />
        {marks.map((mark, i) => <button type="button" key={mark.id} ref={mark.id === selected ? activeMark : undefined}
          className={'annotation mark-' + mark.style + (selected === mark.id ? ' selected' : '')}
          style={{ left: mark.box.x * 100 + '%', top: mark.box.y * 100 + '%', width: mark.box.width * 100 + '%', height: mark.box.height * 100 + '%' }}
          aria-label={'定位意见：' + mark.text} title={mark.text} onClick={() => onSelect(mark.id)}><span>{i + 1}</span></button>)}
      </div> : <Blank title="预览暂不可用" action={<button className="btn btn-quiet" onClick={() => setReloadImage(i => i + 1)}>重试</button>} />}
    </div>
    <PageControls page={page} count={count} onPage={onPage} />
  </>
}

export function Compare({before, after}: {before: Version; after: Version}) {
  const [page, setPage] = useState(1)
  const max = Math.max(before.pages?.length ?? 0, after.pages?.length ?? 0)
  useEffect(() => setPage(1), [before.id, after.id])
  return <>
    <div className="compare-columns">{[before, after].map((version, index) => {
      const current = version.pages?.find(item => item.pageNo === page)
      return <div className="compare-column" key={version.id}>
        <div className="compare-label"><strong>{vlabel(version)} <span>{index === 0 ? '原版' : '改版'}</span></strong><a className="icon-btn" aria-label={'下载 ' + vlabel(version) + ' PDF'} href={fileURL(version.id, undefined, true)}><Download size={16} /></a></div>
        <div className="compare-canvas">{current ? <img alt={vlabel(version) + ' 简历第 ' + page + ' 页'} width={current.width} height={current.height} src={fileURL(version.id, page)} /> : <p>这个版本没有第 {page} 页</p>}</div>
      </div>
    })}</div>
    <PageControls page={page} count={max} onPage={setPage} />
  </>
}
