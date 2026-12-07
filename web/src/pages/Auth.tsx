import { useEffect, useState, type CSSProperties, type FormEvent } from 'react'
import { Check, FileText, Highlighter, LockKeyhole, Mail, PencilLine, ScanLine } from 'lucide-react'
import { api, errorText, json } from '../api'
import { Brand, Busy, ErrorNote } from '../ui'
import type { User } from '../types'

const steps = [
  {title: '扫描简历', label: '扫描', icon: ScanLine, duration: 3500},
  {title: '定位问题', label: '标注', icon: Highlighter, duration: 4600},
  {title: '按意见改写', label: '改写', icon: PencilLine, duration: 5400},
] as const

const scanAreas = ['教育背景', '项目经历', '专业技能']
const original = '负责处理库存相关工作。'
const rewrite = '用 Go 实现库存查询接口，并通过重复提交与并发出库用例验证库存更新。'
const opinion = '“负责处理”看不出你的个人贡献。把实现的接口和实际做过的验证写进同一句。'

function DemoResume({step}: {step: number}) {
  return <div className="demo-art" aria-hidden="true">
    <div className="demo-doc-frame">
      <div className="demo-paper">
        <div className="demo-paper-content">
          <div className="demo-person">
            <div><strong>陈砚宁</strong><span>Go 后端开发实习 · 2028 届</span></div>
            <div className="demo-contact"><span>深圳</span><span>chen@example.net</span></div>
          </div>
          <div className="demo-resume-section">
            <strong className="demo-section-title">教育背景</strong>
            <div className="demo-resume-row"><b>南方示例大学</b><span>2024.09–2028.06</span></div>
            <p>本科 · 计算机科学与技术</p>
          </div>
          <div className="demo-resume-section">
            <strong className="demo-section-title">项目经历</strong>
            <div className="demo-resume-row"><b>校园物资台账</b><span>Go · PostgreSQL</span></div>
            <div className="demo-target">
              <span className="demo-original">{original}</span>
              <span className="demo-revised">{rewrite}</span>
              {step === 1 && <span className="demo-marker">1</span>}
            </div>
            <ul>
              <li>查询接口以 Go 实现，出入库记录存入 PostgreSQL。</li>
              <li>编写重复提交与并发出库用例，验证库存更新。</li>
            </ul>
            <div className="demo-resume-row demo-subproject"><b>接口巡检工具</b><span>Go · Git</span></div>
            <p>定时检查接口状态并记录异常，生成巡检清单。</p>
          </div>
          <div className="demo-resume-section">
            <strong className="demo-section-title">专业技能</strong>
            <p>Go、PostgreSQL、Git</p>
          </div>
          <span className="demo-sample-note">示例简历</span>
        </div>
      </div>
      {step === 0 && <><div className="demo-brackets"><i /><i /><i /><i /></div><div className="scan-line" /></>}
    </div>
  </div>
}

function DemoInspector({step}: {step: number}) {
  if (step === 0) {
    return <div className="demo-inspector demo-inspector-scan" key="scan">
      <div className="demo-file"><FileText size={20} aria-hidden="true" /><div><strong>陈砚宁 · 后端实习.pdf</strong><span>示例 · 1 页</span></div></div>
      <ul className="demo-scan-list">{scanAreas.map(area => <li key={area}><span>{area}</span><Check size={15} aria-hidden="true" /></li>)}</ul>
    </div>
  }
  return <div className="demo-inspector demo-inspector-review">
    <div className="demo-finding">
      <div className="demo-finding-head"><span className="demo-finding-no" aria-hidden="true">1</span><strong>AI 意见</strong><span>项目经历</span></div>
      <p>{opinion}</p>
    </div>
    <div className="demo-quote"><span>原句</span><p>{original}</p></div>
    {step === 2
      ? <div className="demo-quote demo-quote-new"><span><Check size={13} aria-hidden="true" />改写后</span><p>{rewrite}</p></div>
      : <div className="demo-quote"><span>简历里的依据</span><p>已记录库存查询接口，以及重复提交和并发出库测试。</p></div>}
  </div>
}

function ReviewDemo() {
  const motionQuery = '(prefers-reduced-motion: reduce)'
  const [reduced, setReduced] = useState(() => window.matchMedia(motionQuery).matches)
  const [current, setCurrent] = useState(0)
  const step = reduced ? 2 : current
  const {title, icon: Icon, duration} = steps[step]

  useEffect(() => {
    const query = window.matchMedia(motionQuery)
    const update = () => setReduced(query.matches)
    query.addEventListener('change', update)
    return () => query.removeEventListener('change', update)
  }, [motionQuery])

  useEffect(() => {
    if (reduced) return
    const timer = window.setTimeout(() => setCurrent(value => (value + 1) % steps.length), duration)
    return () => window.clearTimeout(timer)
  }, [current, reduced, duration])

  return <section className={'login-demo demo-stage-' + step} aria-label="简历评审操作示例"
    style={{'--step-duration': duration + 'ms'} as CSSProperties}>
    <DemoResume step={step} />
    <div className="demo-sidebar">
      <div className="demo-heading"><Icon aria-hidden="true" /><h2>{title}</h2></div>
      <DemoInspector step={step} />
      <ol className="demo-steps" aria-label="演示进度">{steps.map(({label}, index) =>
        <li key={label} aria-current={step === index ? 'step' : undefined}>
          <span>{label}</span><i aria-hidden="true" />
        </li>)}</ol>
    </div>
  </section>
}

export function Auth({onUser}: {onUser: (user: User) => void}) {
  const [register, setRegister] = useState(false)
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function submit(event: FormEvent) {
    event.preventDefault()
    setBusy(true)
    setError('')
    try {
      const user = await api<User>('/auth/' + (register ? 'register' : 'login'), json('POST', { email, password }))
      onUser(user)
    } catch (err) { setError(errorText(err)) }
    finally { setBusy(false) }
  }
  return <main className="auth-shell">
    <Brand />
    <ReviewDemo />
    <form className="auth-form" onSubmit={submit}>
      <h1>{register ? '创建账号' : '登录简评'}</h1>
      <label className="auth-field"><Mail size={18} strokeWidth={1.7} aria-hidden="true" /><span className="visually-hidden">邮箱</span>
        <input type="email" name="email" autoComplete="email" value={email} onChange={event => setEmail(event.target.value)} placeholder="邮箱地址" required />
      </label>
      <label className="auth-field"><LockKeyhole size={18} strokeWidth={1.7} aria-hidden="true" /><span className="visually-hidden">密码</span>
        <input type="password" name="password" autoComplete={register ? 'new-password' : 'current-password'} value={password} onChange={event => setPassword(event.target.value)} minLength={register ? 8 : undefined} placeholder={register ? '密码，至少 8 个字符' : '密码'} required />
      </label>
      {error && <ErrorNote message={error} />}
      <button className="btn btn-primary auth-submit" type="submit" disabled={busy}>{busy ? <Busy label="正在提交" /> : register ? '注册' : '登录'}</button>
      <p className="auth-switch">{register ? '已有账号？' : '还没有账号？'} <button className="text-button" type="button" disabled={busy} onClick={() => { setRegister(!register); setError(''); setPassword('') }}>{register ? '去登录' : '立即注册'}</button></p>
    </form>
  </main>
}
