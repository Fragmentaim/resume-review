import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { Profiles } from './Profiles'
import { ChevronRight, Cpu, Database, HardDrive, ArrowLeftRight, Layers, MemoryStick, Network, RefreshCw } from 'lucide-react'
import { api, errorText } from '../api'
import { Busy, ErrorNote } from '../ui'
import './performance.css'

type Snapshot = { end: number, series: Record<string, Record<number, number>> }

const queues = [
  ['resume.pages', '页面识别'], ['resume.retry.5s', '5 秒重试'],
  ['resume.retry.30s', '30 秒重试'], ['resume.dead', '死信队列'],
]

const mib = (bytes: number) => Math.round(bytes / 1048576)

const gib = (bytes: number) => (bytes / 1073741824).toFixed(2)
const percent = (ratio?: number) => ratio == null ? '—' : (ratio * 100).toFixed(1) + '%'

function Capacity({icon: Icon, label, used, free, total}: {
  icon: typeof Cpu, label: string, used?: number, free?: number, total?: number
}) {
  const capacity = total ?? (used != null && free != null ? used + free : undefined)
  const ratio = capacity && free != null ? 1 - free / capacity : undefined
  return <div className={ratio != null && ratio >= 0.9 ? 'capacity high' : 'capacity'}>
    <h3><Icon/>{label}</h3>
    <strong>{percent(ratio)}</strong>
    <div className="capacity-track">
      {ratio != null && <span style={{width: percent(ratio)}}/>}
    </div>
    <small>{ratio != null && free != null && capacity != null
      ? `可用 ${gib(free)} GiB，共 ${gib(capacity)} GiB`
      : '暂无采样'}</small>
  </div>
}

export function Performance() {
  const [params] = useSearchParams()
  const profile = params.get('profile')
  return profile === 'cpu' || profile === 'memory' || profile === 'outside' ? <Profiles kind={profile}/> : <Overview/>
}

function Overview() {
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
          timer = window.setTimeout(load, 30000)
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
        <time>最近 15 分钟</time>
        {loading ? <Busy/> : <RefreshCw size={15}/>}
      </button>
    </header>
    {error && <ErrorNote message={error}/>}
    {(error || data && !Object.values(data.series).some(line => Object.keys(line).length)) &&
      <Link className="pf-open" to="?tab=performance&profile=cpu">查看本地剖析<ChevronRight/></Link>}
    {!error && data && <Metrics {...data}/>}
  </section>
}

function Metrics({end, series}: Snapshot) {
  const latest = Math.max(0, ...Object.values(series).map(line => Number(Object.keys(line).at(-1) ?? 0)))
  if (!latest) return <p>最近 15 分钟没有收到云监控数据</p>
  function last(name: string) {
    const line = series[name]
    const time = line && Number(Object.keys(line).at(-1))
    return time && end - time <= 120 ? line[time] : undefined
  }
  function trend(name: string) {
    const points = Object.entries(series[name] ?? {})
    if (points.length < 2) return null
    const values = points.map(([,value]) => value)
    const high = Math.max(...values, 0.001)
    let previous = 0
    const path = points.map(([t, value]) => {
      const cmd = +t - previous > 65 ? 'M' : 'L'
      previous = +t
      return cmd + (900 + +t - end) / 3 + ' ' + (40 - 36 * value / high)
    }).join(' ')
    return <svg viewBox="0 0 300 44" preserveAspectRatio="none" aria-hidden="true">
      <path d={path} stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" fill="none"/>
    </svg>
  }
  const cpu = last('jvm_cpu_recent_utilization')
  const heap = last('jvm_memory_used')
  const limit = last('jvm_memory_limit')
  const rows = [
    ['当前库连接','postgresql_backends'], ['连接上限','postgresql_connection_max'],
    ['数据库锁','postgresql_database_locks'], ['连接池使用中','hikaricp_connections_active'],
    ['空闲连接','hikaricp_connections_idle'], ['等待连接的线程','hikaricp_connections_pending'],
  ]
  return <>
    <div className="perf-meta">阿里云监控<time>{new Date(latest * 1000).toLocaleTimeString('zh-CN')} 采样</time>
      {end - latest > 120 && <span>数据已延迟</span>}
    </div>
    <h2 className="perf-section">服务器</h2>
    <article className="perf-host">
      <div>
        <h3><Cpu/>整机 CPU</h3>
        <strong>{percent(last('system_cpu_usage'))}</strong>
        {trend('system_cpu_usage')}
      </div>
      <Capacity icon={MemoryStick} label="物理内存" total={last('system_memory_limit')}
        free={last('system_linux_memory_available')}/>
      <Capacity icon={ArrowLeftRight} label="交换空间" used={last('system_paging_usage:used')}
        free={last('system_paging_usage:free')}/>
      <Capacity icon={HardDrive} label="系统盘" used={last('system_filesystem_usage:used')}
        free={last('system_filesystem_usage:free')}/>
    </article>
    <h2 className="perf-section">Java 虚拟机</h2>
    <div className="perf-stats">
      <article>
        <h3><Cpu/>进程 CPU<Link className="pf-open" to="?tab=performance&profile=cpu" aria-label="查看进程 CPU剖析">查看剖析<ChevronRight/></Link></h3>
        <strong>{percent(cpu)}</strong>
        {trend('jvm_cpu_recent_utilization')}
      </article>
      <article>
        <h3><MemoryStick/>堆内存<Link className="pf-open" to="?tab=performance&profile=memory" aria-label="查看堆内存剖析">查看剖析<ChevronRight/></Link></h3>
        <strong>{heap == null ? '—' : mib(heap)} <small>{limit && ' / ' + mib(limit)} MiB</small></strong>
        {trend('jvm_memory_used')}
      </article>
      <article>
        <h3><Network/>JVM 线程</h3>
        <strong>{last('jvm_thread_count') ?? '—'}</strong>
        {trend('jvm_thread_count')}
      </article>
    </div>
    <h2 className="perf-section">数据库与消息队列</h2>
    <div className="perf-details">
      <article>
        <h3><Database/>PostgreSQL</h3>
        <dl>{rows.map(([label, name]) => <div key={name}><dt>{label}</dt><dd>{last(name) ?? '—'}</dd></div>)}</dl>
      </article>
      <article>
        <h3><Layers/>RabbitMQ</h3>
        <table>
          <thead><tr><th>队列</th><th>待消费</th><th>未确认</th><th>消费者</th></tr></thead>
          <tbody>{queues.map(([key, name]) => <tr key={key}><th title={key}>{name}</th>
            {['messages_ready','messages_unacked','consumers'].map(metric =>
              <td key={metric}>{last('rabbitmq_detailed_queue_' + metric + ':' + key) ?? '—'}</td>)}
          </tr>)}</tbody>
        </table>
      </article>
    </div>
  </>
}
