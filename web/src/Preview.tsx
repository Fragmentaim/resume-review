import { Fragment, useState, type ReactNode } from 'react'
import { Columns2, Download, FileSearch } from 'lucide-react'
import { fileURL } from './api'
import { Blank } from './ui'
import { roleLabel, vlabel, type Box, type Finding, type Page, type ReviewFilter, type ReviewRole, type Version } from './types'

export type Annotation = { id: string; findingId: string; pageNo: number; box: Box; style: ReviewRole; text: string }

export function annotationsFor(findings: Finding[]): Annotation[] {
  return findings.flatMap(finding => {
    const data = finding.payload
    if (data.locations?.length) return data.locations.map((location, index) => ({
      id: finding.id + '-l' + index, findingId: finding.id, pageNo: location.pageNo,
      box: location.bbox, style: finding.agent, text: data.problem ?? '',
    }))
    if (data.bbox && data.pageNo) return [{
      id: finding.id, findingId: finding.id, pageNo: data.pageNo, box: data.bbox, style: finding.agent, text: data.problem ?? '',
    }]
    return (data.evidence ?? []).flatMap((item, index) => item.bbox && item.pageNo ? [{
      id: finding.id + '-e' + index, findingId: finding.id, pageNo: item.pageNo, box: item.bbox, style: finding.agent, text: item.text,
    }] : [])
  })
}

function DownloadResume({version, showVersion}: {version: Version; showVersion: boolean}) {
  return <a className="btn btn-quiet document-download" aria-label={'下载 ' + vlabel(version) + ' PDF'} href={fileURL(version.id, undefined, true)}>
    <Download size={16} aria-hidden="true" />{showVersion ? '下载 ' + vlabel(version) : '下载'}
  </a>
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
  const url = fileURL(version.id, page.pageNo)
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
  const marksByPage = new Map<number, Annotation[]>()
  for (const mark of annotations) {
    const marks = marksByPage.get(mark.pageNo)
    if (marks) marks.push(mark)
    else marksByPage.set(mark.pageNo, [mark])
  }
  return <>
    {pages.length === 0 && <Blank title="预览暂不可用" />}
    {pages.map((page, index) => <PageImage key={version.id + '/' + page.pageNo} version={version} page={page}
      id={'resume-page-' + page.pageNo} eager={index === 0}>
      {marksByPage.get(page.pageNo)?.map(mark => <button type="button" key={mark.id} id={'annotation-' + mark.id}
        className={'annotation mark-' + mark.style + (selected === mark.id ? ' selected' : '')}
        style={{ left: mark.box.x * 100 + '%', top: mark.box.y * 100 + '%', width: mark.box.width * 100 + '%', height: mark.box.height * 100 + '%' }}
        aria-label={'定位意见：' + mark.text} title={roleLabel[mark.style] + '｜' + mark.text} onClick={() => onSelect(mark)} />)}
    </PageImage>)}
  </>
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
