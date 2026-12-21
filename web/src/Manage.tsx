import { useEffect, useRef, useState } from 'react'
import { Ellipsis, Pencil, Trash2 } from 'lucide-react'
import { api, errorText, json } from './api'
import type { Doc, Version } from './types'
import { ErrorNote } from './ui'

type Props = {
  doc: Doc
  version?: Version
  removed?: () => void
  changed: () => void
}

export function Manage({doc, version, changed, removed}: Props) {
  const [action, setAction] = useState<'rename' | 'remove'>()
  const [busy, setBusy] = useState(false)
  const [fault, setFault] = useState('')
  const dialog = useRef<HTMLDialogElement>(null)
  const menu = useRef<HTMLDetailsElement>(null)
  const rename = action === 'rename'
  const name = version ? 'V' + version.versionNo : doc.title
  useEffect(() => {
    if (!action) return
    dialog.current?.showModal()
    dialog.current?.querySelector('input')?.select()
  }, [action])

  function open(next: typeof action) {
    if (menu.current) menu.current.open = false
    setFault('')
    setAction(next)
  }

  async function submit(form: HTMLFormElement) {
    setBusy(true)
    const path = version ? '/versions/' + version.id : '/documents/' + doc.id
    try {
      const title = String(new FormData(form).get('title') ?? '').trim()
      await api(path, rename ? json('PATCH', {title}) : {method:'DELETE'})
      dialog.current?.close()
      if (!rename && removed) removed()
      else changed()
    } catch (error) {
      setFault(errorText(error))
    } finally {
      setBusy(false)
    }
  }

  return <>
    {version ? <button title="删除当前版本" aria-label="删除当前版本" onClick={() => open('remove')}><Trash2 size={16}/></button> :
      <details className="manage" ref={menu} onBlur={e => {
        if (!e.currentTarget.contains(e.relatedTarget)) e.currentTarget.open = false
      }} onKeyDown={e => {if (e.key === 'Escape') e.currentTarget.open = false}}>
        <summary aria-label={'管理简历 ' + doc.title}><Ellipsis size={19}/></summary>
        <div>
          <button onClick={() => open('rename')}><Pencil size={15}/>重命名简历</button>
          <button className="danger" onClick={() => open('remove')}><Trash2 size={15}/>删除简历</button>
        </div>
      </details>}
    {action && <dialog ref={dialog} className="manage-dialog" aria-label={rename ? '重命名简历' : '确认删除'}
      onCancel={e => {if (busy) e.preventDefault()}} onClose={() => setAction(undefined)}>
      <form onSubmit={e => {e.preventDefault(); void submit(e.currentTarget)}}>
        <h2>{rename ? '重命名简历' : '删除「' + name + '」？'}</h2>
        {rename ? <input name="title" aria-label="简历名称" defaultValue={name} required pattern=".*\S.*" maxLength={120}/> :
          <p>{version ? '这版的文件、批注和团队会话将永久删除。其他版本会保留，子版本将上移一层。' :
          '所有版本、批注、草稿和团队会话将永久删除，无法恢复。'}</p>}
        {fault && <ErrorNote message={fault}/>}
        <footer>
          <button type="button" disabled={busy} onClick={() => dialog.current?.close()}>取消</button>
          <button disabled={busy} className={rename ? '' : 'destructive'}>{busy ? '处理中…' : rename ? '保存' : '确认删除'}</button>
        </footer>
      </form>
    </dialog>}
  </>
}
