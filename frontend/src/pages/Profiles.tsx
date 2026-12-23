import { useEffect, useMemo, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { ArrowLeft, Cpu, MemoryStick, RefreshCw, RotateCcw } from 'lucide-react'
import { api, errorText } from '../api'
import { Busy, ErrorNote } from '../ui'
import './profiles.css'

type Graph = { names: string[], levels: {values: string[]}[], total?: string }
type Frame = { name: string, x: number, size: number, self: number, depth: number }
type Kind = 'cpu' | 'memory' | 'outside'

function decode(graph: Graph) {
  const frames: Frame[] = []
  graph.levels.forEach(({values}, depth) => {
    let x = 0
    for (let i = 0; i < values.length; i += 4) {
      const [skip, size, self, id] = values.slice(i, i + 4).map(Number)
      x += skip
      frames.push({ name: graph.names[id], x, size, self, depth })
      x += size
    }
  })
  return frames
}

function short(name: string) {
  if (name === 'total') return '全部调用'
  if (name === 'other') return '其他调用'
  return name.split('/').pop()!.replace(/\$\$Lambda.*/, ' λ')
}

function amount(value: number, cpu: boolean) {
  if (cpu) return value >= 1e9 ? (value / 1e9).toFixed(2) + ' s' : (value / 1e6).toFixed(1) + ' ms'
  if (value >= 2 ** 30) return (value / 2 ** 30).toFixed(2) + ' GiB'
  return value >= 2 ** 20 ? (value / 2 ** 20).toFixed(1) + ' MiB' : (value / 1024).toFixed(1) + ' KiB'
}

function FlameGraph({graph, cpu}: {graph: Graph, cpu: boolean}) {
  const frames = useMemo(() => decode(graph), [graph])
  const stack = useRef<HTMLDivElement>(null)
  const [path, setPath] = useState<Frame[]>([])
  const [hover, setHover] = useState<Frame>()
  const focus = path.at(-1) ?? frames[0]
  const current = hover ?? focus
  const percent = (value: number) => value > 0 && value < focus.size / 1000 ? '<0.1%' : (100 * value / focus.size).toFixed(1) + '%'
  const visible = useMemo(() => frames.filter(f => f.depth >= focus.depth &&
    f.x >= focus.x && f.x + f.size <= focus.x + focus.size), [frames, focus])
  const hotspots = useMemo(() => {
    const sums = new Map<string, {frame: Frame, self: number}>()
    for (const frame of visible) {
      if (!frame.self || frame.name === 'other') continue
      const entry = sums.get(frame.name)
      if (!entry) sums.set(frame.name, {frame, self:frame.self})
      else {
        entry.self += frame.self
        if (entry.frame.self < frame.self) entry.frame = frame
      }
    }
    return [...sums.values()].sort((a,b) => b.self - a.self).slice(0, 8)
  }, [visible])
  function zoom(next: Frame[]) {
    setHover(undefined)
    setPath(next)
    stack.current?.scrollTo(0, 0)
  }
  function select(frame: Frame) {
    if (frame !== focus) zoom([...path, frame])
  }
  return <>
    <section className="pf-card">
      <div className="pf-row">
        <h2>调用火焰图</h2>
        {path.length > 0 && <div>
          <button onClick={() => zoom(path.slice(0,-1))}><ArrowLeft/>上一级</button>
          <button onClick={() => zoom([])}><RotateCcw/>复位</button>
        </div>}
      </div>
      <div className="pf-inspect">
        <span title={current.name}>{current.depth ? current.name : cpu ? 'CPU 采样时间' : '采样分配量'}</span>
        <b>{amount(current.size, cpu)}　{percent(current.size)}</b>
      </div>
      <div id="profile-stack" ref={stack} style={{maxHeight: (visible[visible.length - 1].depth - focus.depth + 1) * 23}} onMouseLeave={() => setHover(undefined)}>
        {visible.map(frame => {
          const ratio = frame.size / focus.size
          if (ratio < .001) return null
          const label = short(frame.name)
          return <button key={frame.depth + ':' + frame.x} aria-label={label + ' ' + percent(frame.size)}
            title={frame.name} onMouseEnter={() => setHover(frame)} onFocus={() => setHover(frame)}
            onBlur={() => setHover(undefined)} onClick={() => select(frame)}
            style={{top:(frame.depth-focus.depth)*23, left:100*(frame.x-focus.x)/focus.size+'%',
              width:ratio*100+'%', backgroundColor:frame.name.startsWith('cn/byfragments/') ? '#a4e1d4' :
                'hsl(' + ((cpu ? 22 : 204) + (frame.depth*7 + frame.name.length)%24) + ' 86% ' + (89-12*ratio) + '%)'}}>
            {ratio > .035 && label}
          </button>
        })}
      </div>
    </section>
    <section className="pf-card">
      <div className="pf-row"><h2>热点方法</h2><span>自身占比</span></div>
      {hotspots.map(({frame,self}) => <button className="pf-hot" key={frame.name}
        title={frame.name} onClick={() => select(frame)}>
        <span>{short(frame.name)}{short(frame.name) !== frame.name && <small>{frame.name}</small>}</span>
        <i><i style={{width:100 * self / focus.size + '%'}}/></i>
        <b>{percent(self)}</b>
      </button>)}
      {!hotspots.length && <p>当前范围没有独立方法样本</p>}
    </section>
  </>
}

export function Profiles({kind}: {kind: Kind}) {
  const [, setParams] = useSearchParams()
  const setKind = (profile: Kind) => setParams({tab: 'performance', profile}, {replace: true})
  const [minutes, setMinutes] = useState(15)
  const [refresh, setRefresh] = useState(0)
  const [result, setResult] = useState<{flamegraph?: Graph}>()
  const [error, setError] = useState('')
  const cpu = kind === 'cpu'
  useEffect(() => {
    const controller = new AbortController()
    const {signal} = controller
    setResult(undefined)
    setError('')
    api<{flamegraph?: Graph}>(`/admin/profiles/${kind}?minutes=${minutes}`, {signal})
      .then(setResult).catch(e => { if (!signal.aborted) setError(errorText(e)) })
    return () => controller.abort()
  }, [kind, minutes, refresh])
  return <section className="profiles">
    <header className="pf-row">
      <Link className="pf-back" to="?tab=performance"><ArrowLeft/>性能概览</Link>
      <div>
        <select aria-label="时间范围" value={minutes} onChange={e => setMinutes(+e.target.value)}>
          <option value="15">最近 15 分钟</option><option value="60">最近 1 小时</option>
          <option value="1440">最近 24 小时</option><option value="10080">最近 7 天</option>
        </select>
        <button aria-label="刷新剖析数据" onClick={() => setRefresh(n => n + 1)}><RefreshCw/></button>
      </div>
    </header>
    <div className="pf-row">
      <div className="pf-tabs">
        <button aria-pressed={cpu} onClick={() => setKind('cpu')}><Cpu/>CPU</button>
        <button aria-pressed={!cpu} onClick={() => cpu && setKind('memory')}><MemoryStick/>内存分配</button>
      </div>
      {!cpu && <select aria-label="分配位置" value={kind} onChange={e => setKind(e.target.value as Kind)}>
        <option value="memory">TLAB 内</option><option value="outside">TLAB 外</option>
      </select>}
    </div>
    {error ? <ErrorNote message={error}/> : !result ? <Busy/> : Number(result.flamegraph?.total) > 0
      ? <FlameGraph graph={result.flamegraph!} cpu={cpu}/>
      : <p>这段时间没有采样数据</p>}
  </section>
}
