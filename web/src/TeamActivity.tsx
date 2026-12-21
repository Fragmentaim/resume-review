import { useState } from 'react'
import { ArrowRight, ChevronRight, CircleAlert, CircleCheck, LoaderCircle } from 'lucide-react'
import { fileURL } from './api'
import { roleLabel, type Role } from './types'

export type Speaker = Role | 'user'
const names = {...roleLabel, user: '我'}
export type Choice = {id: string; label: string; consequence?: string}
export type Chat = {
  id: string; by: Speaker; ts: string
  data: {
    text: string; to: Speaker[] | null; message_mode: string; reply_to?: string
    question?: {context?: string; prompt: string; options?: Choice[]}
    answer?: {option_id?: string; text?: string}
  }
}
export type Part = {
  actor: Role; ts: string; text?: string; tool?: string; call?: string; status?: 'running' | 'done' | 'failed'
  input?: Record<string, unknown>; output?: string[]; images?: number
}

const palette = {
  advisor: ['#dae6ff', '#304f98', '#272838', '#ffcfad'],
  editor: ['#d5f3e8', '#147464', '#392e30', '#f3bc93'],
  designer: ['#ffe3d4', '#c55539', '#8c3927', '#ffdbbc'],
  reviewer: ['#e8e0ff', '#6653ac', '#454059', '#f4bd98'],
  user: ['#eceef2', '#526075', '#293044', '#ffcdab'],
}

export function Avatar({who}: {who: Speaker}) {
  const [bg, shirt, hair, skin] = palette[who] ?? palette.user
  return <svg className="portrait" aria-hidden="true" viewBox="0 0 40 40">
    <rect width="40" height="40" rx="20" fill={bg}/>
    {who === 'designer' && <path d="M8 29Q3 5 20 5T32 30Z" fill={hair}/>}
    <path d="M4 41Q6 30 20 30T36 41" fill={shirt}/>
    <path d="M17 27v4q3 5 6 0v-4" fill={skin}/>
    <path d="M11 17Q10 7 20 7T29 17Q34 16 30 22L29 22Q28 30 20 30T11 22Q6 18 11 17" fill={skin}/>
    <path fill={hair} d={who === 'designer' ? 'M9 22Q6 5 20 5T30 22L27 15Q20 16 17 10Q16 16 11 17Z'
      : who === 'editor' ? 'M10 20Q5 13 10 10Q9 6 15 7Q18 2 23 6Q31 4 30 12Q34 14 29 20L27 13Q22 16 15 13L12 15Z'
      : who === 'reviewer' ? 'M10 20L9 11Q9 6 16 6L28 5L26 8Q34 9 29 20L27 13L13 13Z'
      : 'M11 20Q6 15 10 10L8 9Q22 0 27 8Q33 9 29 20L26 12Q20 17 13 15Z'}/>
    <g fill="#352733"><circle cx="16" cy="20" r="1"/><circle cx="24" cy="20" r="1"/></g>
    <g fill="none" stroke="#47303a" strokeWidth="1.15" strokeLinecap="round">
      {(who === 'reviewer' || who === 'advisor') && <><circle cx="15.5" cy="20" r="3.5"/><circle cx="24.5" cy="20" r="3.5"/><path d="M19 20h2"/></>}
      <path d="M18 25q2 2 4 0"/>
    </g>
    {who === 'designer' && <path d="M11 12l3-3" stroke="#ffd55c" strokeWidth="2" strokeLinecap="round"/>}
  </svg>
}

function person(s: string) {
  return Object.hasOwn(names, s) ? names[s as Speaker] : '团队'
}

export function chinese(text: string) {
  return text.replace(/\b(advisor|designer|editor|reviewer)\b/gi, id => person(id.toLowerCase()))
    .replace(/^(?:Recommended|Recommendation)\s*[:：].*$/gim, '')
    .replace(/^Reply with [A-D]\b.*$/gim, '').trim()
}

export function Prose({text}: {text: string}) {
  return <p className="chat-prose">{chinese(text).split(/(\*\*[^*]+\*\*|`[^`]+`)/g).map((s, i) =>
    s.startsWith('**') ? <strong key={i}>{s.slice(2,-2)}</strong> : s.startsWith('`') ? <code key={i}>{s.slice(1,-1)}</code> : s)}</p>
}

export function From({by, to, ts}: {by: Speaker; to?: Speaker[] | null; ts?: string}) {
  const time = ts && new Date(ts).toLocaleTimeString('zh-CN', {hour: '2-digit', minute: '2-digit', hour12: false})
  return <div className="chat-from">
    <strong>{person(by)}</strong>
    {!!to?.length && <><ArrowRight size={12}/><span>{to.map(id => id === 'user' ? '你' : person(id)).join('、')}</span></>}
    {time && <time dateTime={ts}>{time}</time>}
  </div>
}

const tools: Record<string, string> = {
  Read: '读取草稿', Edit: '编辑草稿', Write: '写入草稿',
  view_resume: '查看简历原图', get_ocr_blocks: '读取简历段落', list_annotations: '查看已有批注',
  add_annotation: '添加原文批注', show_job_match: '核对岗位要求', read_draft: '读取草稿',
  write_draft: '修改草稿', render_draft: '预览排版', submit_draft: '提交候选稿',
  cccc_message_send: '发送消息', cccc_message_reply: '回复消息', cccc_inbox_read: '查看收件箱',
  cccc_inbox_mark_read: '标记已读', cccc_context_get: '查看团队进度', cccc_task: '管理团队任务',
}
const fields: Record<string, string> = {
  file_path:'文件', content:'文件内容', old_string:'原文', new_string:'改为',
  to:'收件人', text:'内容', page_no:'页码', block_ids:'段落', problem:'问题', job_title:'岗位', requirements:'岗位要求',
  title:'标题', action:'操作', checklist:'检查项', notes:'说明', detail:'范围', insight:'判断依据', summary:'摘要',
  prompt:'问题', options:'选项', label:'选项', consequence:'影响', question:'提问', mode:'方式', limit:'数量',
  html:'正文源码', css:'排版样式', blocks:'段落', status:'状态', reason:'依据', matched:'是否满足', requirement:'要求',
  agentId:'提出人', blockIds:'段落', ignored:'已忽略', tasks:'任务', total:'总数', success:'操作成功', messages:'消息',
  annotation_id:'批注编号', job_match_id:'匹配记录', revision:'修订编号', error:'错误', message:'说明', changes:'变更',
  assignee:'负责人', description:'说明', by:'发送人', context:'背景', result:'结果', data:'内容', name:'名称',
}
const words: Record<string,string> = {
  send:'发送', request_reply:'请求回答', done:'已完成', true:'是', false:'否', active:'进行中', completed:'已完成',
  list:'列出任务', create:'创建任务', update:'更新任务', get:'查看任务', pending:'待处理', processing:'处理中',
  compact:'简要', full:'全部', summary:'摘要', queued:'排队中', succeeded:'已完成', failed:'失败', user:'用户',
  all:'所有成员', open:'待处理', in_progress:'进行中', blocked:'等待前置任务', brief:'简要', minimal:'精简',
}
function format(value: unknown): string {
  if (value == null) return ''
  if (Array.isArray(value)) return value.map(format).filter(Boolean).join('\n')
  if (typeof value !== 'object') return words[String(value)] ?? chinese(String(value))
  const obj = value as Record<string,unknown>
  if ('blocks' in obj && Array.isArray(obj.blocks)) return '第 ' + obj.page_no + ' 页\n' + obj.blocks.map(b => b.id + '  ' + b.text).join('\n')
  return Object.entries(obj).filter(([k]) => Object.hasOwn(fields,k))
    .map(([k,v]) => {
      const text = format(v)
      return text && fields[k] + '　' + text
    }).filter(Boolean).join('\n')
}

function result(text: string) {
  try { return JSON.parse(text) } catch { return text }
}
export function receipt(part: Part) {
  if (!part.tool?.startsWith('cccc_message_') || !part.output?.length) return
  return result(part.output[0])?.event
}

export function Tool({part, version}: {part: Part; version: string}) {
  const [open, setOpen] = useState(false)
  const name = part.tool!
  const error = part.status === 'failed'
  const active = part.status === 'running'
  const page = Number(part.input?.page_no)
  const label = tools[name] ?? '调用工具'
  const input = format(part.input) || (['view_resume','get_ocr_blocks'].includes(name) ? '简历全部页面' : '无需额外参数')
  const output = () => {
    if (active) return '等待返回…'
    const event = receipt(part)
    if (event) return event.data?.to?.length ? '已发给' + event.data.to.map(person).join('、') : '消息已送达'
    const values = (part.output ?? []).map(result)
    if (error) {
      const msg = values.map(format).join('\n')
      return /[\u4e00-\u9fa5]/.test(msg) ? msg : '调用失败，未获得可用结果'
    }
    if (name === 'cccc_context_get') {
      const ctx = values[0]
      return '已读取团队进度' + (ctx?.tasks_version != null ? ' · 任务版本 ' + ctx.tasks_version : '')
    }
    if (part.images) return '共返回 ' + part.images + ' 张页图'
    if (name === 'list_annotations' && values[0]?.length === 0) return '暂无批注'
    if (name === 'cccc_inbox_read') {
      const letters = values[0]?.messages ?? []
      return ['收到 ' + letters.length + ' 条消息', format(letters)].filter(Boolean).join('\n')
    }
    const text = values.map(format).filter(Boolean).join('\n')
    if (text && !text.startsWith('{') && !text.startsWith('[')) return text
    if (text.endsWith('…')) return '结果较长，仅展示部分文字\n' + Array.from(text.matchAll(/"text"\s*:\s*"([^"]+)"/g), m => chinese(m[1])).join('\n')
    return '已完成，未返回文字'
  }
  return <details className="chat-tool" onToggle={e => setOpen(e.currentTarget.open)}>
    <summary>
      {active ? <LoaderCircle size={14} className="spin"/> : error ? <CircleAlert size={14}/> : <CircleCheck size={14}/>}
      {label}{page > 0 && <span>第 {page} 页</span>}
      <span className="tool-state">{active ? '执行中' : error ? '失败' : '完成'}</span><ChevronRight size={14}/>
    </summary>
    {open && <div className="tool-data">
      <b>输入</b><pre>{input}</pre><b>输出</b><pre>{output()}</pre>
      {name === 'view_resume' && !!part.images && <div className="tool-thumbs">{Array.from({length:part.images},(_,i) =>
        <a key={i} href={fileURL(version,page || i+1)} target="_blank" rel="noreferrer"><img alt={'第 '+ (page || i+1)+' 页原图'} src={fileURL(version,page || i+1)}/></a>)}</div>}
    </div>}
  </details>
}
