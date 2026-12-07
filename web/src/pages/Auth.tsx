import { useEffect, useState, type FormEvent } from 'react'
import { Check, Highlighter, LockKeyhole, Mail, Pause, PencilLine, Play, ScanLine } from 'lucide-react'
import { api, errorText, json } from '../api'
import { Brand, Busy, ErrorNote } from '../ui'
import type { User } from '../types'

const steps = [
  {title: '扫描简历', label: '扫描', icon: ScanLine},
  {title: '标出问题', label: '标注', icon: Highlighter},
  {title: '展示修改', label: '改写', icon: PencilLine},
] as const

function ReviewDemo() {
  const [step, setStep] = useState(0)
  const [paused, setPaused] = useState(() => window.matchMedia('(prefers-reduced-motion: reduce)').matches)
  useEffect(() => {
    if (paused) return
    const timer = window.setTimeout(() => setStep((step + 1) % steps.length), 3500)
    return () => window.clearTimeout(timer)
  }, [step, paused])
  return <section className="login-demo" aria-label="简历评审操作示例">
    <div className="login-demo-top">
      <h2>{steps[step].title}</h2>
      <button type="button" className="icon-btn demo-play" aria-label={paused ? '播放演示' : '暂停演示'} onClick={() => setPaused(value => !value)}>
        {paused ? <Play size={15} aria-hidden="true" /> : <Pause size={15} aria-hidden="true" />}
      </button>
    </div>
    <div className={'demo-art demo-stage-' + step + (paused ? ' demo-paused' : '')} aria-hidden="true">
      <div className="demo-scan">
        <div className="demo-paper">
          <div className="demo-paper-heading"><strong>后端开发实习</strong><span>求职简历</span></div>
          <div className="demo-section">教育背景</div>
          <div className="demo-rule" /><div className="demo-rule short" />
          <div className="demo-section">项目经历</div>
          <div className="demo-example">
            <span className="demo-before">负责处理库存相关工作</span>
            <span className="demo-after">实现库存查询接口，验证并发出库</span>
          </div>
          <div className="demo-rule" /><div className="demo-rule medium" />
          <div className="demo-section">技能</div>
          <div className="demo-rule short" />
        </div>
        {step === 0 && <><div className="demo-brackets"><i /><i /><i /><i /></div><div className="scan-line" /></>}
        {step === 1 && <span className="demo-callout">项目描述偏泛</span>}
        {step === 2 && <span className="demo-callout demo-checked"><Check size={13} />改写完成</span>}
      </div>
    </div>
    <div className="demo-steps" aria-label="选择演示步骤">{steps.map(({title, label, icon: Icon}, index) =>
      <button key={title} type="button" className={step === index ? 'current' : ''} aria-label={title} aria-pressed={step === index}
        onClick={() => { setStep(index); setPaused(true) }}><Icon size={17} aria-hidden="true" />{label}</button>)}</div>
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
