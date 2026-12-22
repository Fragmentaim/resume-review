import { useEffect, useState } from 'react'
import { Clock3, Layers2, Plus, Search } from 'lucide-react'
import { Link, useNavigate } from 'react-router-dom'
import { api, errorText, pageURL } from '../api'
import { Blank, Busy, ErrorNote } from '../ui'
import { Upload } from '../Upload'
import { timestamp } from '../types'
import type { DocSummary } from '../types'
import { Manage } from '../Manage'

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
  const [query, setQuery] = useState('')
  const visible = docs?.filter(doc => doc.title.toLowerCase().includes(query.trim().toLowerCase()))
  function openUpload() { setUpload(true) }
  return <main className="shell home">
    <div className="home-heading">
      <h1>我的简历</h1>
      {!!docs?.length && <label className="library-search"><Search size={16}/><input type="search" placeholder="搜索简历" aria-label="搜索简历" value={query} onChange={e=>setQuery(e.target.value)}/></label>}
      {!!docs?.length && <button type="button" className="btn btn-primary" onClick={openUpload}><Plus size={18} />上传简历</button>}
    </div>
    {error && <div className="retry-line"><ErrorNote message={error} /><button className="btn btn-quiet" onClick={load}>重试</button></div>}
    {!docs && !error && <div className="panel loading-panel"><Busy label="正在加载简历" /></div>}
    {docs?.length === 0 && <section className="empty-library">
      <div className="empty-sheet" aria-hidden="true"><span/><i/><i/><i/><i/></div>
      <h2>从一份简历开始</h2>
      <button className="btn btn-primary" onClick={openUpload}><Plus size={17}/>上传简历</button>
    </section>}
    {docs?.length && !visible?.length ? <Blank title="没有匹配的简历">试试更短的关键词</Blank> : null}
    {!!visible?.length && <div className="doc-grid">
      {visible.map(doc => <article key={doc.id} className="doc-card"><Link to={'/documents/' + doc.id}>
        <div className="doc-cover"><img src={pageURL(doc.currentVersionId, 1)} alt="" loading="lazy" decoding="async" /></div>
        <div className="doc-info">
          <div className="doc-name">
            <h2 title={doc.title}>{doc.title}</h2>
          </div>
          <div className="doc-meta">
            <span><Layers2 size={14} strokeWidth={1.7} aria-hidden="true" />{doc.versionCount} 个版本</span>
            <time dateTime={doc.updatedAt}><Clock3 size={14} strokeWidth={1.7} aria-hidden="true" />更新于 {timestamp(doc.updatedAt)}</time>
          </div>
        </div>
      </Link><Manage doc={doc} changed={load}/></article>)}
    </div>}
    {upload && <Upload close={() => setUpload(false)} done={item => nav('/documents/' + item.id)} />}
  </main>
}
