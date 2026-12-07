import { useState, type FormEvent } from 'react'
import { ArrowRight, FileText, ScanLine } from 'lucide-react'
import { api, errorText, json } from '../api'
import { Brand, Busy, ErrorNote } from '../ui'
import type { User } from '../types'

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
    <div className="auth-story">
      <Brand />
      <div className="auth-intro">
        <div className="auth-title">简历评审工作台</div>
        <p>检查排版与内容，结合目标岗位审阅，再把改稿和原版放在一起对照。</p>
      </div>
      <div className="auth-art" aria-hidden="true">
        <div className="paper-ghost ghost-back" />
        <div className="paper-ghost ghost-front"><FileText size={27} strokeWidth={1.4} /><i /><i /><i /><span /><i /><i /><span /><i /><i /></div>
        <div className="paper-scan"><ScanLine size={22} /></div>
      </div>
    </div>
    <section className="auth-form-area">
      <form className="auth-form" onSubmit={submit}>
        <h1>{register ? '创建账号' : '登录简评'}</h1>
        <p>{register ? '创建你的个人简历空间。' : '登录后查看你的简历和历史评审。'}</p>
        <label>邮箱<input type="email" name="email" autoComplete="email" value={email} onChange={event => setEmail(event.target.value)} placeholder="you@example.com" required /></label>
        <label>密码<input type="password" name="password" autoComplete={register ? 'new-password' : 'current-password'} value={password} onChange={event => setPassword(event.target.value)} minLength={register ? 8 : undefined} placeholder={register ? '至少 8 个字符' : '输入你的密码'} required /></label>
        {error && <ErrorNote message={error} />}
        <button className="btn btn-primary auth-submit" type="submit" disabled={busy}>{busy ? <Busy label="正在提交" /> : <>{register ? '注册' : '登录'}<ArrowRight size={17} /></>}</button>
        <p className="auth-switch">{register ? '已有账号？' : '还没有账号？'} <button className="text-button" type="button" disabled={busy} onClick={() => { setRegister(!register); setError(''); setPassword('') }}>{register ? '去登录' : '立即注册'}</button></p>
      </form>
    </section>
  </main>
}
