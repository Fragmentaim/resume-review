import { ChevronDown, Check, Columns2, FileSearch, FileUp, GitBranch, ScanLine } from 'lucide-react'
import { vlabel, type Version } from './types'

type Props = {
  versions: Version[]; current: Version; parent?: Version;
  comparing: boolean;
  hasAnnotations: boolean; showAnnotations: boolean;
  onVersion: (id: string) => void; onUpload: () => void;
  onCompare: (comparing: boolean) => void;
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
  versions, current, parent, comparing, hasAnnotations, showAnnotations,
  onVersion, onUpload, onCompare, onToggleAnnotations,
}: Props) {
  const currentLabel = <><GitBranch size={16} aria-hidden="true" /><strong>{vlabel(current)}</strong><span>{versionSource(current)}</span></>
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
  </section>
}
