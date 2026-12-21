import { ChevronRight, ChevronDown, Check, Pencil, X, CircleCheck, FileUp, RotateCcw, ScanLine } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { errorText } from './api'
import { Busy } from './ui'
import { vlabel, type Version } from './types'

type Props = {
  versions: Version[]; current: Version;
  parsing: boolean; failedPages: number[]; retrying: boolean; onRetry: () => void;
  hasAnnotations: boolean; showAnnotations: boolean;
  onRename: (version: Version, name: string) => Promise<void>;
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
  const [collapsed, setCollapsed] = useState(false)
  return <li className="version-node">
    <div className="version-line">
    <button className="version-item" type="button" aria-current={current ? 'true' : undefined}
      onClick={() => { if (!current) onVersion(version.id) }}>
      <span className="version-dot" aria-hidden="true" />
      <strong>{vlabel(version)}</strong><span title={version.name}>{version.name || versionSource(version)}</span>
      {version.name && <small>{versionSource(version)}</small>}

    </button>
    {children.length > 0 && <button className="icon-btn branch-toggle" type="button" aria-label={(collapsed ? '展开 ' : '折叠 ') + vlabel(version)} aria-expanded={!collapsed} onClick={() => setCollapsed(!collapsed)}><ChevronRight size={15}/></button>}
    </div>
    {children.length > 0 && !collapsed && <ul className={'version-children' + (children.length > 1 ? ' version-fork' : '')} role="list">
      {children.map(child => <VersionBranch key={child.version.id} node={child} selected={selected} onVersion={onVersion} />)}
    </ul>}
  </li>
}

export function WorkspaceControls({
  versions, current, parsing, failedPages, retrying, onRetry, hasAnnotations, showAnnotations, onRename, onVersion, onUpload, onToggleAnnotations,
}: Props) {
  const menu = useRef<HTMLDivElement>(null)
  const [open, setOpen] = useState(false)
  const [editing, setEditing] = useState(false)
  const [error, setError] = useState('')
  const [saving, setSaving] = useState(false)
  const pages = current.pages ?? []
  const complete = pages.filter(page => page.ocrStatus === 'succeeded').length
  const label = current.name || versionSource(current)
  useEffect(() => {
    if (!open) return
    menu.current?.querySelector('[aria-current="true"]')?.scrollIntoView({block:'nearest'})
    function dismiss(e: PointerEvent) {
      if (!menu.current?.contains(e.target as Node)) setOpen(false)
    }
    function escape(e: KeyboardEvent) {
      if (e.key === 'Escape') setOpen(false)
    }
    document.addEventListener('pointerdown', dismiss)
    document.addEventListener('keydown', escape)
    return () => {
      document.removeEventListener('pointerdown', dismiss)
      document.removeEventListener('keydown', escape)
    }
  }, [open])
  async function save(name: string) {
    if (name === current.name) { setEditing(false); return }
    setSaving(true)
    try {
      await onRename(current, name)
      setEditing(false)
    } catch (err) {
      setError(errorText(err))
    } finally { setSaving(false) }
  }
  return <>
    <div className="version-switch" ref={menu}>
      {editing ? <form className="rename-version" onSubmit={e => {
        e.preventDefault()
        void save(String(new FormData(e.currentTarget).get('name')).trim())
      }} onKeyDown={e => { if (e.key === 'Escape' && !e.nativeEvent.isComposing) setEditing(false) }}>
        <input name="name" aria-label="版本名称" placeholder="版本名称" autoFocus onFocus={e => e.target.select()}
          maxLength={40} defaultValue={current.name} disabled={saving} />
        <button disabled={saving} title="保存" aria-label="保存"><Check size={16}/></button>
        <button disabled={saving} type="button" title="取消" aria-label="取消" onClick={() => setEditing(false)}><X size={16}/></button>
        {error && <span role="alert">{error}</span>}
      </form> : <>
        <button className="version-trigger" aria-expanded={open} title="切换版本" aria-label="切换版本" onClick={() => setOpen(!open)}>
          <strong>{vlabel(current)}</strong><span>{label}</span><ChevronDown size={14}/>
        </button>
        <button className="rename-trigger" aria-label="重命名" title="重命名" onClick={() => {
          setOpen(false); setError(''); setEditing(true)
        }}><Pencil size={14}/></button>
      </>}
      {open && <ul className="version-tree" aria-label="版本关系" role="list">
        {buildVersionTree(versions).map(node => <VersionBranch key={node.version.id} node={node} selected={current.id}
          onVersion={id => {setOpen(false); onVersion(id)}} />)}
      </ul>}
    </div>
    <button className="upload-version" title="上传新版本" aria-label="上传新版本" onClick={onUpload}><FileUp size={17}/></button>
    <span className="page-progress" role="status">
      {failedPages.length ? <button className="trace-error" title={'第 ' + failedPages.join('、') + ' 页解析失败'} disabled={retrying} onClick={onRetry}><RotateCcw size={14}/>重试</button>
        : parsing ? <Busy label={complete + '/' + pages.length} />
        : <span title={'已解析 ' + complete + ' 页'}><CircleCheck size={14}/>{complete} 页</span>}
    </span>
    {hasAnnotations && <button title="显示标注" aria-label="显示标注" aria-pressed={showAnnotations} onClick={onToggleAnnotations}><ScanLine size={17}/></button>}
  </>
}
