import { useEffect, useState } from 'react'
import { ArrowUpRight, Clock3, FileText, Plus } from 'lucide-react'
import { Link, useNavigate } from 'react-router-dom'
import { api, errorText, fileURL } from '../api'
import { Blank, Busy, ErrorNote } from '../ui'
import { Upload } from '../Upload'
import { timestamp } from '../types'
import type { DocSummary } from '../types'

export function Home() {
  const nav = useNavigate()
  const [docs, setDocs] = useState<DocSummary[] | null>(null)
  const [error, setError] = useState('')
  const [upload, setUpload] = useState(false)
  function load() {
    setError('')
    api<DocSummary[]>('/documents').then(setDocs).catch(err => setError(errorText(err)))
  }
  useEffect(load, [])
  function openUpload() { setUpload(true) }
  return <main className="shell home">
    <div className="home-heading">
      <div><h1>我的简历</h1><p>上传 PDF，审阅简历，在同一个空间管理每次修改。</p></div>
      <button type="button" className="btn btn-primary" onClick={openUpload}><Plus size={18} />上传简历</button>
    </div>
    {error && <div className="retry-line"><ErrorNote message={error} /><button className="btn btn-quiet" onClick={load}>重试</button></div>}
    {!docs && !error && <div className="panel loading-panel"><Busy label="正在加载简历" /></div>}
    {docs?.length === 0 && <div className="panel home-empty"><Blank title="上传第一份简历">每份简历可以保留多个版本，原件和改稿都可以查看。</Blank></div>}
    {!!docs?.length && <div className="doc-grid">
      {docs.map(doc => <Link key={doc.id} className="doc-card" to={'/documents/' + doc.id}>
        <div className="doc-cover"><img src={fileURL(doc.latestVersionId, 1)} alt="" loading="lazy" /><span className="doc-version">V{doc.versionCount}</span></div>
        <div className="doc-info"><div className="doc-name"><FileText size={17} /><strong>{doc.title}</strong><ArrowUpRight className="card-arrow" size={18} /></div>
          <div className="doc-meta"><span>{doc.versionCount} 个版本</span><span><Clock3 size={13} />{timestamp(doc.updatedAt)}</span></div>
        </div>
      </Link>)}
    </div>}
    {upload && <Upload close={() => setUpload(false)} done={item => nav('/documents/' + item.id)} />}
  </main>
}
