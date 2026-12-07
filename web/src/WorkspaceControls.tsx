import { ChevronDown, ChevronLeft, ChevronRight, Check, Columns2, Download, FileSearch, FileUp, GitBranch, ScanLine } from 'lucide-react'
import { fileURL } from './api'
import { vlabel, type Version } from './types'

type Props = {
  versions: Version[]; current: Version; parent?: Version;
  comparing: boolean; page: number; pageCount: number;
  hasAnnotations: boolean; showAnnotations: boolean;
  onVersion: (id: string) => void; onUpload: () => void;
  onCompare: (comparing: boolean) => void; onPage: (page: number) => void;
  onToggleAnnotations: () => void;
}

function versionSource(version: Version) {
  if (version.source === 'ai') return 'AI 改稿'
  return version.parentVersionId ? '上传版本' : '原始版本'
}

function closeVersionPicker(picker: HTMLDetailsElement) {
  picker.open = false
  picker.querySelector('summary')?.focus({ preventScroll: true })
}

export function WorkspaceControls({
  versions, current, parent, comparing, page, pageCount, hasAnnotations, showAnnotations,
  onVersion, onUpload, onCompare, onPage, onToggleAnnotations,
}: Props) {
  const currentLabel = <><GitBranch size={16} aria-hidden="true" /><strong>{vlabel(current)}</strong><span>{versionSource(current)}</span></>
  const downloads = comparing && parent ? [parent, current] : [current]
  return <section className="panel document-controls" aria-labelledby="document-controls-title">
    <div className="document-controls-head">
      <h2 id="document-controls-title">简历版本</h2>
      <button className="btn btn-quiet version-upload" type="button" onClick={onUpload}><FileUp size={16} aria-hidden="true" />上传新版本</button>
    </div>
    {versions.length > 1 ? <details className="version-picker" onKeyDown={event => {
      if (event.key !== 'Escape' || !event.currentTarget.open) return
      event.preventDefault()
      closeVersionPicker(event.currentTarget)
    }}>
      <summary className="version-current" aria-label={'切换简历版本，当前 ' + vlabel(current) + ' ' + versionSource(current)}>
        {currentLabel}<ChevronDown className="version-chevron" size={18} aria-hidden="true" />
      </summary>
      <ul className="version-options">
        {versions.map(version => <li key={version.id}>
          <button type="button" aria-pressed={version.id === current.id} onClick={event => {
            const picker = event.currentTarget.closest('details')
            if (picker) closeVersionPicker(picker)
            if (version.id !== current.id) onVersion(version.id)
          }}>
            <strong>{vlabel(version)}</strong><span>{versionSource(version)}</span>
            {version.id === current.id && <Check size={16} aria-hidden="true" />}
          </button>
        </li>)}
      </ul>
    </details> : <div className="version-current">{currentLabel}</div>}
    {(parent || hasAnnotations) && <div className="document-view-actions">
      {parent && <div className="view-switch" role="group" aria-label="预览方式">
        <button type="button" aria-pressed={!comparing} onClick={() => onCompare(false)}><FileSearch size={16} aria-hidden="true" />预览</button>
        <button type="button" aria-pressed={comparing} onClick={() => onCompare(true)}><Columns2 size={16} aria-hidden="true" />对比 {vlabel(parent)}</button>
      </div>}
      {!comparing && hasAnnotations && <button className="btn btn-quiet mark-switch" type="button" aria-pressed={showAnnotations} onClick={onToggleAnnotations}><ScanLine size={16} aria-hidden="true" />标注</button>}
    </div>}
    <div className="document-reader-actions">
      {pageCount > 0 && <div className="page-controls" role="group" aria-label="简历分页">
        {pageCount > 1 && <button type="button" className="icon-btn" aria-label="上一页" disabled={page <= 1} onClick={() => onPage(page - 1)}><ChevronLeft size={18} aria-hidden="true" /></button>}
        <span aria-live="polite">{page} / {pageCount} 页</span>
        {pageCount > 1 && <button type="button" className="icon-btn" aria-label="下一页" disabled={page >= pageCount} onClick={() => onPage(page + 1)}><ChevronRight size={18} aria-hidden="true" /></button>}
      </div>}
      <div className="document-downloads">
        {downloads.map(version => <a key={version.id} className="btn btn-quiet" aria-label={'下载 ' + vlabel(version) + ' PDF'} href={fileURL(version.id, undefined, true)}>
          <Download size={16} aria-hidden="true" />{comparing ? vlabel(version) : '下载'}
        </a>)}
      </div>
    </div>
  </section>
}
