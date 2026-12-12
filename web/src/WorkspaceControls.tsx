import { Check, CircleCheck, FileUp, RotateCcw, ScanLine } from 'lucide-react'
import { useEffect, useRef } from 'react'
import { Busy } from './ui'
import { vlabel, type Version } from './types'

type Props = {
  versions: Version[]; current: Version;
  parsing: boolean; failedPages: number[]; retrying: boolean; onRetry: () => void;
  hasAnnotations: boolean; showAnnotations: boolean;
  onVersion: (id: string) => void; onUpload: () => void;
  onToggleAnnotations: () => void;
}

function versionSource(version: Version) {
  if (version.source === 'ai') return 'AI 改稿'
  return version.parentVersionId ? '上传版本' : '原始版本'
}

type VersionNode = { version: Version; children: VersionNode[] }

function buildVersionTree(versions: Version[]) {
  const ordered = [...versions].sort((left, right) => left.versionNo - right.versionNo)
  const nodes = new Map<string, VersionNode>(ordered.map(version => [version.id, { version, children: [] }]))
  const roots: VersionNode[] = []
  for (const node of nodes.values()) {
    const parent = nodes.get(node.version.parentVersionId ?? '')
    if (parent && parent.version.versionNo < node.version.versionNo) parent.children.push(node)
    else roots.push(node)
  }
  return roots
}

function VersionBranch({node, selected, onVersion}: {
  node: VersionNode; selected: string; onVersion: (id: string) => void;
}) {
  const {version, children} = node
  const current = version.id === selected
  return <li className="version-node">
    <button className="version-item" type="button" aria-current={current ? 'true' : undefined}
      onClick={() => { if (!current) onVersion(version.id) }}>
      <span className="version-dot" aria-hidden="true" />
      <strong>{vlabel(version)}</strong><span>{versionSource(version)}</span>
      {current && <Check size={16} aria-hidden="true" />}
    </button>
    {children.length > 0 && <ul className={'version-children' + (children.length > 1 ? ' version-fork' : '')} role="list">
      {children.map(child => <VersionBranch key={child.version.id} node={child} selected={selected} onVersion={onVersion} />)}
    </ul>}
  </li>
}

export function WorkspaceControls({
  versions, current, parsing, failedPages, retrying, onRetry, hasAnnotations, showAnnotations, onVersion, onUpload, onToggleAnnotations,
}: Props) {
  const tree = useRef<HTMLUListElement>(null)
  const roots = buildVersionTree(versions)
  const pages = current.pages ?? []
  const complete = pages.filter(page => page.ocrStatus === 'succeeded').length
  useEffect(() => {
    const list = tree.current
    const row = list?.querySelector('[aria-current="true"]')
    if (!list || !row) return
    const bounds = list.getBoundingClientRect()
    const selected = row.getBoundingClientRect()
    if (selected.top < bounds.top) list.scrollTop += selected.top - bounds.top
    else if (selected.bottom > bounds.bottom) list.scrollTop += selected.bottom - bounds.bottom
  }, [current.id, versions])
  return <section className="panel document-controls" aria-labelledby="document-controls-title">
    <div className="document-controls-head">
      <h2 id="document-controls-title">简历版本</h2>
      <button className="btn btn-quiet version-upload" type="button" onClick={onUpload}><FileUp size={16} aria-hidden="true" />上传新版本</button>
    </div>
    <ul className="version-tree" ref={tree} aria-label="版本关系" role="list">
      {roots.map(node => <VersionBranch key={node.version.id} node={node} selected={current.id} onVersion={onVersion} />)}
    </ul>
    <div className="page-progress" role="status">
      {failedPages.length > 0 ?
        <><span className="trace-error">第 {failedPages.join('、')} 页解析失败</span>
          <button className="btn btn-quiet" type="button" disabled={retrying} onClick={onRetry}><RotateCcw size={14} />重试失败页</button></>
        : parsing ? <Busy label={'正在识别简历 · ' + complete + ' / ' + pages.length + ' 页'} />
        : <span><CircleCheck size={15} />已解析 {complete} 页</span>}
    {hasAnnotations && <button className="btn btn-quiet mark-switch" type="button" aria-pressed={showAnnotations} onClick={onToggleAnnotations}><ScanLine size={16} aria-hidden="true" />标注</button>}
    </div>
  </section>
}
