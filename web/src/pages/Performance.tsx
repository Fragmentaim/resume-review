import { useEffect, useState } from 'react'
import { Cpu, Database, Layers, MemoryStick, Network, RefreshCw } from 'lucide-react'
import { api, errorText } from '../api'
import { Busy, ErrorNote } from '../ui'
import './performance.css'

type Snapshot = {
  at: string
  cpu: number
  heap: number
  limit: number
  threads: number
  peak: number
  daemon: number
  database: { connections: number, max: number, blocked: number, active: number, idle: number, waiting: number, capacity: number }
  queues: Record<string, { messages_ready: number, messages_unacked: number, consumers: number }>
}

const queues = [
  ['resume.pages', '页面识别'], ['resume.retry.5s', '5 秒重试'],
  ['resume.retry.30s', '30 秒重试'], ['resume.dead', '死信队列'],
]

const mib = (bytes: number) => Math.round(bytes / 1048576)

export function Performance() {
  const [data, setData] = useState<Snapshot>()
  const [error, setError] = useState('')
  const [refresh, setRefresh] = useState(0)
  const [loading, setLoading] = useState(true)
  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    let timer: number
    async function load() {
      window.clearTimeout(timer)
      if (document.hidden) return
      setLoading(true)
      try {
        const result = await api<Snapshot>('/admin/performance', { signal })
        setData(result)
        setError('')
      } catch (e) {
        if (!signal.aborted) setError(errorText(e))
      } finally {
        if (!signal.aborted) {
          setLoading(false)
          timer = window.setTimeout(load, 15000)
        }
      }
    }
    void load()
    return () => { controller.abort(); window.clearTimeout(timer) }
  }, [refresh])
  useEffect(() => {
    const resume = () => { if (!document.hidden) setRefresh(n => n + 1) }
    document.addEventListener('visibilitychange', resume)
    return () => document.removeEventListener('visibilitychange', resume)
  }, [])
  return <section className="perf">
    <header><h1>性能监控</h1>
      <button disabled={loading} onClick={() => setRefresh(n => n + 1)} aria-label="刷新性能数据">
        {data && <time>{new Date(data.at).toLocaleTimeString('zh-CN')} 更新</time>}
        {loading ? <Busy/> : <RefreshCw size={15}/>}
      </button>
    </header>
    {error && <ErrorNote message={error}/>}
    {data && <Metrics {...data}/>}
  </section>
}

function Metrics({cpu, heap, limit, threads, peak, daemon, database: db, queues: mq}: Snapshot) {
  return <>
    <div className="perf-stats">
      <article>
        <h2><Cpu/>进程 CPU</h2>
        <strong>{cpu < 0 ? '—' : (cpu * 100).toFixed(1) + '%'}</strong>
        {cpu >= 0 && <progress aria-label="进程 CPU" value={cpu} max={1}/>}
      </article>
      <article>
        <h2><MemoryStick/>堆内存</h2>
        <strong>{mib(heap)} <small>{limit > 0 && ' / ' + mib(limit)} MiB</small></strong>
        {limit > 0 && <progress aria-label="堆内存" value={heap} max={limit}/>}
      </article>
      <article>
        <h2><Network/>JVM 线程</h2>
        <strong>{threads}</strong>
        <div className="perf-meta"><span>守护 {daemon}</span><span>峰值 {peak}</span></div>
      </article>
    </div>
    <div className="perf-details">
      <article>
        <h2><Database/>PostgreSQL</h2>
        <dl>
          <dt>当前库连接</dt><dd>{db.connections}</dd>
          <dt>实例连接上限</dt><dd>{db.max}</dd>
          <dt>等待锁</dt><dd>{db.blocked}</dd>
          <dt>连接池使用中</dt><dd>{db.active} / {db.capacity}</dd>
          <dt>空闲连接</dt><dd>{db.idle}</dd>
          <dt>等待连接的线程</dt><dd>{db.waiting}</dd>
        </dl>
      </article>
      <article>
        <h2><Layers/>RabbitMQ</h2>
        {Object.keys(mq).length ? <table>
          <thead><tr><th>队列</th><th>待消费</th><th>未确认</th><th>消费者</th></tr></thead>
          <tbody>{queues.map(([key, name]) => {
            const q = mq[key]
            return <tr key={key}><th title={key}>{name}</th>
              <td>{q?.messages_ready ?? '—'}</td><td>{q?.messages_unacked ?? '—'}</td><td>{q?.consumers ?? '—'}</td></tr>
          })}</tbody>
        </table> : <p>暂时无法获取队列指标</p>}
      </article>
    </div>
  </>
}
