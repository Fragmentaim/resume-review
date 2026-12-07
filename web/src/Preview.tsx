import { useEffect, useState } from 'react'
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

export function Preview({version, page, selected, annotations, onSelect}: {
  version: Version; page: number; selected: string; annotations: Annotation[]; onSelect: (id: string) => void;
}) {
  const [failedImage, setFailedImage] = useState(false)
  const [reloadImage, setReloadImage] = useState(0)
  const current = version.pages?.find(item => item.pageNo === page)
  useEffect(() => setFailedImage(false), [version.id, page, reloadImage])
  if (!current || failedImage) return <Blank title="预览暂不可用" action={<button className="btn btn-quiet" onClick={() => setReloadImage(i => i + 1)}>重试</button>} />
  const marks = annotations.filter(item => item.pageNo === page)
  return <div className="paper" style={{ aspectRatio: current.width + '/' + current.height }}>
    <img key={version.id + '/' + page + '/' + reloadImage} src={fileURL(version.id, page) + (reloadImage ? '&retry=' + reloadImage : '')} alt={vlabel(version) + ' 简历第 ' + page + ' 页'} onError={() => setFailedImage(true)} />
    {marks.map((mark, i) => <button type="button" key={mark.id} id={'annotation-' + mark.id}
      className={'annotation mark-' + mark.style + (selected === mark.id ? ' selected' : '')}
      style={{ left: mark.box.x * 100 + '%', top: mark.box.y * 100 + '%', width: mark.box.width * 100 + '%', height: mark.box.height * 100 + '%' }}
      aria-label={'定位意见：' + mark.text} title={mark.text} onClick={() => onSelect(mark.id)}><span>{i + 1}</span></button>)}
  </div>
}

export function Compare({before, after, page}: {before: Version; after: Version; page: number}) {
  return <div className="compare-columns">{[before, after].map((version, index) => {
    const current = version.pages?.find(item => item.pageNo === page)
    return <div className="compare-column" key={version.id}>
      <p className="compare-label"><strong>{vlabel(version)}</strong>{index === 0 ? '原版' : '改版'}</p>
      {current ? <img className="compare-paper" alt={vlabel(version) + ' 简历第 ' + page + ' 页'} width={current.width} height={current.height} src={fileURL(version.id, page)} /> :
        <p className="compare-missing">这个版本没有第 {page} 页</p>}
    </div>
  })}</div>
}
