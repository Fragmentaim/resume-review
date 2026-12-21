import { useEffect, useRef, useState, type FormEvent } from 'react'
import { FileText, FileUp, X } from 'lucide-react'
import { api, errorText } from './api'
import { Busy, ErrorNote } from './ui'
import type { DocSummary, Version } from './types'

const formats = ['pdf', 'doc', 'docx', 'xls', 'xlsx', 'ppt', 'pptx', 'jpg', 'jpeg', 'png']

type Props = {
  documentId?: string; parent?: Version; close: () => void; done: (result: DocSummary | Version) => void
}
export function Upload({documentId, parent, close, done}: Props) {
  const dialog = useRef<HTMLDialogElement>(null)
  const input = useRef<HTMLInputElement>(null)
  const [file, setFile] = useState<File | null>(null)
  const [title, setTitle] = useState('')
  const [drag, setDrag] = useState(false)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState('')
  useEffect(() => {
    const node = dialog.current
    node?.showModal()
    return () => node?.close()
  }, [])
  function select(candidate?: File) {
    if (!candidate) return
    if (!formats.some(ext => candidate.name.toLowerCase().endsWith('.' + ext)) || candidate.size > 10 * 1024 * 1024) {
      setFile(null)
      setError('请选择 10 MB 以内的 PDF、Office 文档、JPG 或 PNG 图片')
      return
    }
    setError('')
    if (!documentId && (!title || title === file?.name.replace(/\.[^.]+$/, '').slice(0,120))) {
      setTitle(candidate.name.replace(/\.[^.]+$/, '').slice(0,120))
    }
    setFile(candidate)
  }
  async function submit(event: FormEvent) {
    event.preventDefault()
    if (!file || saving) return
    setSaving(true)
    setError('')
    const form = new FormData()
    form.set('file', file)
    if (parent) form.set('parentVersionId', parent.id)
    if (!documentId && title.trim()) form.set('title', title.trim())
    try {
      const route = documentId ? '/documents/' + documentId + '/versions' : '/documents'
      const body = await api<DocSummary | Version>(route, { method: 'POST', body: form })
      done(body)
    } catch (err) { setError(errorText(err)) }
    finally { setSaving(false) }
  }
  return <dialog className="upload-dialog" ref={dialog} aria-labelledby="upload-title" onCancel={event => {event.preventDefault(); if (!saving) close()}}>
    <form className="dialog-body" onSubmit={submit}>
      <header><div><h2 id="upload-title">{documentId ? '上传新版本' : '上传简历'}</h2>
        {parent && <p>基于 V{parent.versionNo} 添加一个版本。</p>}
      </div><button className="icon-btn" aria-label="关闭上传" type="button" onClick={close} disabled={saving}><X size={19} /></button></header>
      <input ref={input} className="visually-hidden" type="file" accept={formats.map(ext => '.' + ext).join(',')} aria-label="选择简历文件" tabIndex={-1} onChange={event => {select(event.target.files?.[0]); event.target.value = ''}} />
      <button className={'dropzone' + (drag ? ' dragging' : '')} type="button" disabled={saving} onClick={() => input.current?.click()}
        onDragOver={event => {event.preventDefault(); setDrag(true)}} onDragLeave={() => setDrag(false)}
        onDrop={event => {event.preventDefault(); setDrag(false); if (!saving) select(event.dataTransfer.files[0])}}>
        <span className="blank-icon">{file ? <FileText size={22} /> : <FileUp size={22} />}</span>
        <strong title={file?.name}>{file ? file.name : '选择文件或拖到这里'}</strong>
        {file ? <span>{(file.size / 1024).toFixed(0)} KB　更换文件</span> :
          <><span className="formats">{['PDF','Word','Excel','PPT','JPG','PNG'].map(ext => <small key={ext}>{ext}</small>)}</span>
          <span>最多 20 页，文件不超过 10 MB</span></>}
      </button>
      {!documentId && file && <label>简历名称<input type="text" value={title} onChange={event => setTitle(event.target.value)} maxLength={120} placeholder="默认使用文件名" disabled={saving}/></label>}
      {error && <ErrorNote message={error} />}
      <footer><button className="btn btn-quiet" type="button" onClick={close} disabled={saving}>取消</button><button className="btn btn-primary" type="submit" disabled={!file || saving}>{saving ? <Busy label="正在上传并生成预览" /> : '确认上传'}</button></footer>
    </form>
  </dialog>
}
