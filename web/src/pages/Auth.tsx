import { useEffect, useState, type CSSProperties, type FormEvent } from 'react'
import { BriefcaseBusiness, Check, ClipboardCheck, CodeXml, GraduationCap, Highlighter, LockKeyhole, Mail, MessageSquareText, PencilLine, Quote, ScanLine } from 'lucide-react'
import { api, errorText, json } from '../api'
import { Brand, Busy, ErrorNote } from '../ui'
import type { User } from '../types'

const steps = [
  {title: '扫描简历', label: '扫描', icon: ScanLine, tone: 'scan', duration: 3900},
  {title: '定位问题', label: '标注', icon: Highlighter, tone: 'finding', duration: 5700},
  {title: '按意见改写', label: '改写', icon: PencilLine, tone: 'rewrite', duration: 6500},
] as const

const scanAreas = [
  {name: '教育背景', detail: '南方示例大学，2028 届本科', icon: GraduationCap, tone: 'education'},
  {name: '项目经历', detail: '校园物资台账、接口巡检工具', icon: BriefcaseBusiness, tone: 'project'},
  {name: '专业技能', detail: 'Go、PostgreSQL、Git', icon: CodeXml, tone: 'skills'},
]
const motionQuery = '(prefers-reduced-motion: reduce)'
const original = '负责处理库存相关工作。'
const rewrite = '用 Go 实现库存查询接口，并通过重复提交与并发出库用例验证库存更新。'
const opinion = '“负责处理”太笼统。写清你实现了哪个接口、怎么验证。'

function DemoResume({step}: {step: number}) {
  return <div className="demo-art" aria-label="简历示例">
    <div className="demo-doc-frame" aria-hidden="true">
      <div className="demo-paper">
        <div className="demo-paper-content">
          <div className="demo-person">
            <div><strong>陈砚宁</strong><span>Go 后端开发实习</span></div>
            <div className="demo-contact"><span>2028 届本科</span><span>深圳</span><span>chen@example.net</span></div>
          </div>
          <div className="demo-resume-section">
            <strong className="demo-section-title">教育背景</strong>
            <div className="demo-resume-row"><b>南方示例大学</b><span>2024.09–2028.06</span></div>
            <p>计算机科学与技术本科</p>
          </div>
          <div className="demo-resume-section">
            <strong className="demo-section-title">项目经历</strong>
            <div className="demo-project">
              <div className="demo-resume-row"><b>校园物资台账</b><span>2026.03–2026.06</span></div>
              <p className="demo-stack">Go、PostgreSQL</p>
              <div className="demo-target">
                {step === 2
                  ? <span className="demo-revised">{rewrite}</span>
                  : <span className="demo-original">{original}</span>}
              </div>
              {step === 2
                ? <p>使用 PostgreSQL 保存出入库记录。</p>
                : <p>使用 Go 开发库存查询接口，以 PostgreSQL 保存出入库记录。测试覆盖重复提交和并发出库。</p>}
            </div>
            <div className="demo-project">
              <div className="demo-resume-row"><b>接口巡检工具</b><span>2026.01–2026.02</span></div>
              <p className="demo-stack">Go、Git</p>
              <p>定时检查接口状态，记录异常并生成巡检清单。</p>
            </div>
          </div>
          <div className="demo-resume-section">
            <strong className="demo-section-title">专业技能</strong>
            <dl className="demo-skill-list">
              <dt>后端开发</dt><dd>Go、HTTP 接口</dd>
              <dt>数据与工具</dt><dd>PostgreSQL、Git</dd>
            </dl>
          </div>
        </div>
      </div>
      {step === 0 && <><div className="demo-brackets"><i /><i /><i /><i /></div><div className="scan-line" /></>}
    </div>
  </div>
}

function DemoInspector({step}: {step: number}) {
  if (step === 0) {
    return <div className="demo-inspector demo-inspector-scan" key="scan">
      <div className="demo-scan-label">读取简历章节</div>
      <ul className="demo-scan-list">{scanAreas.map(({name, detail, icon: Icon, tone}) =>
        <li key={name} className={'demo-tone-' + tone}>
          <span className="demo-symbol"><Icon size={20} aria-hidden="true" /></span>
          <div className="demo-scan-copy"><strong>{name}</strong><span>{detail}</span></div>
          <Check className="demo-scan-complete" size={16} aria-label="已读取" />
        </li>)}</ul>
    </div>
  }
  const revised = step === 2
  const ResultIcon = revised ? Check : ClipboardCheck
  return <div className="demo-inspector demo-inspector-review">
    <div className="demo-review-note demo-tone-finding">
      <span className="demo-symbol"><MessageSquareText size={18} aria-hidden="true" /></span>
      <div className="demo-review-copy">
        <div className="demo-note-title"><strong>AI 意见</strong><span className="demo-note-context">项目经历</span></div>
        <p>{opinion}</p>
      </div>
    </div>
    <div className="demo-review-note demo-tone-original">
      <span className="demo-symbol"><Quote size={18} aria-hidden="true" /></span>
      <div className="demo-review-copy"><strong>原句</strong><p>{original}</p></div>
    </div>
    <div className={'demo-review-note ' + (revised ? 'demo-tone-rewrite' : 'demo-tone-project')}>
      <span className="demo-symbol"><ResultIcon size={18} aria-hidden="true" /></span>
      <div className="demo-review-copy">
        <strong>{revised ? '改写后' : '简历里的依据'}</strong>
        <p>{revised ? rewrite : '已记录库存查询接口，以及重复提交和并发出库测试。'}</p>
      </div>
    </div>
  </div>
}

function ReviewDemo() {
  const [reduced, setReduced] = useState(() => window.matchMedia(motionQuery).matches)
  const [current, setCurrent] = useState<number | null>(null)
  const [pointerPreview, setPointerPreview] = useState(false)
  const [keyboardPreview, setKeyboardPreview] = useState(false)
  const step = current ?? (reduced ? steps.length - 1 : 0)
  const {title, icon: Icon, tone, duration} = steps[step]
  const paused = reduced || pointerPreview || keyboardPreview

  useEffect(() => {
    const query = window.matchMedia(motionQuery)
    const update = () => setReduced(query.matches)
    query.addEventListener('change', update)
    return () => query.removeEventListener('change', update)
  }, [])

  useEffect(() => {
    if (paused) return
    const timer = window.setTimeout(() => setCurrent((step + 1) % steps.length), duration)
    return () => window.clearTimeout(timer)
  }, [step, paused, duration])

  return <section className={'login-demo demo-stage-' + step} aria-label="简历评审操作示例"
    style={{'--step-duration': duration + 'ms'} as CSSProperties}>
    <DemoResume step={step} />
    <div className="demo-sidebar">
      <div className={'demo-heading demo-tone-' + tone}><span className="demo-symbol"><Icon size={24} aria-hidden="true" /></span><h2>{title}</h2></div>
      <div className="demo-inspector-slot">
        {steps.map(({label}, index) => <div key={label} className="demo-inspector-pane"
          aria-hidden={index === step ? undefined : true}><DemoInspector step={index} /></div>)}
      </div>
      <ol className="demo-steps" aria-label="演示进度" onPointerLeave={() => setPointerPreview(false)}
        onBlur={event => { if (!event.currentTarget.contains(event.relatedTarget)) setKeyboardPreview(false) }}>
        {steps.map(({label, icon: StepIcon, tone: stepTone}, index) =>
        <li key={label} className={'demo-tone-' + stepTone} aria-current={step === index ? 'step' : undefined}
          onPointerEnter={event => {
            if (event.pointerType === 'mouse') {
              setPointerPreview(true)
              setCurrent(index)
            }
          }}>
          <button type="button" aria-pressed={step === index} onClick={() => setCurrent(index)}
            onFocus={event => {
              const visible = event.currentTarget.matches(':focus-visible')
              setKeyboardPreview(visible)
              if (visible) setCurrent(index)
            }}>
            <StepIcon size={16} aria-hidden="true" /><span>{label}</span>
          </button>
          <i className={paused ? 'demo-step-held' : undefined} aria-hidden="true" />
        </li>)}</ol>
    </div>
  </section>
}

export function Auth({onUser}: {onUser: (user: User) => void}) {
  const [mode, setMode] = useState<'email' | 'password'>()
  const [register, setRegister] = useState(false)
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [code, setCode] = useState('')
  const [codeSent, setCodeSent] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const emailMode = mode === 'email'
  useEffect(() => {
    const controller = new AbortController()
    api<{mode: 'email' | 'password'}>('/auth/config', { signal: controller.signal }).then(data => {
      if (!controller.signal.aborted) setMode(data.mode)
    }).catch((err: unknown) => {
      if (!controller.signal.aborted) setError(errorText(err))
    })
    return () => controller.abort()
  }, [])

  async function sendCode() {
    setBusy(true)
    setError('')
    try {
      await api<void>('/auth/code', json('POST', { email }))
      setCode('')
      setCodeSent(true)
    } catch (err) { setError(errorText(err)) }
    finally { setBusy(false) }
  }

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (!mode || busy) return
    if (emailMode && !codeSent) {
      await sendCode()
      return
    }
    setBusy(true)
    setError('')
    try {
      const payload = emailMode ? { email, code } : { email, password }
      const user = await api<User>('/auth/' + (register ? 'register' : 'login'), json('POST', payload))
      onUser(user)
    } catch (err) { setError(errorText(err)) }
    finally { setBusy(false) }
  }
  return <main className="auth-shell">
    <Brand />
    <ReviewDemo />
    {!mode ? <section className="auth-form"><h1>登录简评</h1>
      {error ? <><ErrorNote message={error} /><button className="btn btn-primary auth-submit" onClick={() => window.location.reload()}>重试</button></>
        : <Busy label="正在加载登录方式" />}
    </section> : <form className="auth-form" onSubmit={submit}>
      <h1>{register ? '创建账号' : '登录简评'}</h1>
      <div className="auth-fields">
        <label className="auth-field"><Mail size={18} strokeWidth={1.65} aria-hidden="true" /><span className="visually-hidden">邮箱</span>
          <input type="email" name="email" autoComplete="email" value={email} disabled={busy} onChange={event => {
            setEmail(event.target.value)
            setCodeSent(false)
            setCode('')
            setError('')
          }} placeholder="邮箱地址" required />
        </label>
        {emailMode ? codeSent && <label className="auth-field"><LockKeyhole size={18} strokeWidth={1.65} aria-hidden="true" />
          <span className="visually-hidden">验证码</span>
          <input type="text" name="code" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" maxLength={6}
            value={code} onChange={event => setCode(event.target.value)} placeholder="6 位验证码" required />
        </label> : <label className="auth-field"><LockKeyhole size={18} strokeWidth={1.65} aria-hidden="true" /><span className="visually-hidden">密码</span>
          <input type="password" name="password" autoComplete={register ? 'new-password' : 'current-password'} value={password} onChange={event => setPassword(event.target.value)} minLength={register ? 8 : undefined} placeholder={register ? '密码，至少 8 个字符' : '密码'} required />
        </label>}
      </div>
      {error && <ErrorNote message={error} />}
      <button className="btn btn-primary auth-submit" type="submit" disabled={busy}>{busy ? <Busy label="正在提交" />
        : emailMode && !codeSent ? '获取验证码' : register ? '注册' : '登录'}</button>
      {emailMode ? codeSent && <p className="auth-switch"><span role="status">验证码已发送，请查收邮箱。</span>
        <button className="text-button" type="button" disabled={busy} onClick={() => void sendCode()}>重新发送</button>
      </p> : <p className="auth-switch">{register ? '已有账号？' : '还没有账号？'} <button className="text-button" type="button" disabled={busy} onClick={() => { setRegister(!register); setError(''); setPassword('') }}>{register ? '去登录' : '立即注册'}</button></p>}
    </form>}
  </main>
}
