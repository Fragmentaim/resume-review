import Markdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { memo, useState } from 'react'
import { ArrowRight, ChevronRight, CircleAlert, CircleCheck, LoaderCircle } from 'lucide-react'
import { pageURL } from './api'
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

function person(s: string) {
  return Object.hasOwn(names, s) ? names[s as Speaker] : '团队'
}

export function chinese(text: string) {
  return text.replace(/\b(advisor|designer|editor|reviewer)\b/gi, id => person(id.toLowerCase()))
    .replace(/^(?:Recommended|Recommendation)\s*[:：].*$/gim, '')
    .replace(/^Reply with [A-D]\b.*$/gim, '').trim()
}

export const Prose = memo(function Prose({text}: {text: string}) {
  return <div className="chat-prose">
    <Markdown remarkPlugins={[remarkGfm]} skipHtml components={{
      img: ({alt}) => <>{alt}</>,
      table: ({children}) => <div className="md-grid"><table>{children}</table></div>,
    }}>{text}</Markdown>
  </div>
})

export function From({by, to, ts}: {by: Speaker; to?: Speaker[] | null; ts?: string}) {
  const time = ts && new Date(ts).toLocaleTimeString('zh-CN', {hour: '2-digit', minute: '2-digit', hour12: false})
  return <div className="chat-from">
    <strong>{person(by)}</strong>
    {!!to?.length && <><ArrowRight size={12}/><span>{to.map(id => id === 'user' ? '你' : person(id)).join('、')}</span></>}
    {time && <time dateTime={ts}>{time}</time>}
  </div>
}

const tools: Record<string, string> = {
  cccc_actor:'查看团队成员', cccc_agent_state:'同步工作状态', cccc_repo:'查看工作区',
  cccc_capability_search:'查找可用工具', cccc_capability_use:'使用团队能力', cccc_help:'查看协作说明',
  cccc_message_history:'查看历史消息', cccc_file:'读取工作区文件',
  Skill: '加载技能', Glob: '查找文件', Grep: '搜索正文', cccc_bootstrap: '了解团队分工',
  Read: '读取草稿', Edit: '编辑草稿', Write: '写入草稿',
  view_resume: '查看简历原图', get_ocr_blocks: '读取简历段落', list_annotations: '查看已有批注',
  add_annotation: '添加原文批注', show_job_match: '核对岗位要求', read_draft: '读取草稿',
  write_draft: '修改草稿', render_draft: '预览排版', submit_draft: '提交候选稿',
  cccc_message_send: '发送消息', cccc_message_reply: '回复消息', cccc_inbox_read: '查看收件箱',
  cccc_inbox_mark_read: '标记已读', cccc_context_get: '查看团队进度', cccc_task: '管理团队任务',
}
const fields: Record<string, string> = {
  skill:'技能', file_path:'文件', content:'文件内容', old_string:'原文', new_string:'改为',
  to:'收件人', text:'内容', page_no:'页码', annotations:'批注', block_ids:'段落', problem:'问题', job_title:'岗位', requirements:'岗位要求',
  title:'标题', action:'操作', checklist:'检查项', notes:'说明', detail:'范围', insight:'判断依据', summary:'摘要',
  prompt:'问题', options:'选项', label:'选项', consequence:'影响', question:'提问', mode:'方式', limit:'数量',
  html:'正文源码', css:'排版样式', blocks:'段落', status:'状态', reason:'依据', matched:'是否满足', requirement:'要求',
  agentId:'提出人', blockIds:'段落', ignored:'已忽略', tasks:'任务', total:'总数', success:'操作成功', messages:'消息',
  annotation_ids:'批注编号', job_match_id:'匹配记录', revision:'修订编号', error:'错误', message:'说明', changes:'变更',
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
function receipt(part: Part) {
  if (!part.tool?.startsWith('cccc_message_') || !part.output?.length) return
  return result(part.output[0])?.event
}

function toolLabel(part: Part) {
  const action = part.input?.action
  if (part.tool === 'cccc_task') {
    if (action === 'create') {
      const assignee = part.input?.assignee
      return typeof assignee === 'string' && assignee ? '分配任务给' + person(assignee) : '创建任务'
    }
    if (action === 'update') return '更新任务'
    if (action === 'list' || action === 'get') return '查看任务'
  }
  return tools[part.tool!] ?? part.tool
}

function failedCall(part: Part) {
  return part.status === 'failed' || (part.tool?.startsWith('cccc_') && part.output?.some(text => result(text)?.error?.code))
}

export function ToolGroup({calls, version}: {calls: Part[]; version: string}) {
  const [open, setOpen] = useState(false)
  const running = calls.find(p => p.status === 'running')
  const assigned = calls.filter(p => p.tool === 'cccc_task' && p.input?.action === 'create' &&
    p.input.assignee && p.status === 'done' && !failedCall(p)).length
  const failed = calls.filter(failedCall).length
  return <details className="tool-group" onToggle={e => setOpen(e.currentTarget.open)}>
    <summary>
      {running ? <><LoaderCircle className="spin" size={14}/>{person(running.actor)}正在{toolLabel(running)}</> :
        <>{assigned > 0 && '已分配 ' + assigned + ' 项任务，'}调用了 {calls.length} 次工具</>}
      {!!failed && <span>{failed} 次失败</span>}
      <ChevronRight size={14}/>
    </summary>
    {open && calls.map((part,i) => <Tool key={part.call ?? i} part={part} version={version}/>)}
  </details>
}

function Tool({part, version}: {part: Part; version: string}) {
  const [open, setOpen] = useState(false)
  const name = part.tool!
  const error = failedCall(part)
  const active = part.status === 'running'
  const page = Number(part.input?.page_no)
  const label = toolLabel(part)
  const input = format(part.input) || (['view_resume','get_ocr_blocks'].includes(name) ? '简历全部页面' : '无需额外参数')
  const output = () => {
    if (active) return '等待返回…'
    const event = receipt(part)
    if (event) return event.data?.to?.length ? '已发给' + event.data.to.map(person).join('、') : '消息已送达'
    const values = (part.output ?? []).map(result)
    if (error) {
      if (values.some(v => v?.error?.code === 'task_conflict')) return '任务已由其他成员更新，请以团队进度为准。'
      const msg = values.map(format).join('\n')
      return /[\u4e00-\u9fa5]/.test(msg) ? msg : '调用失败，未获得可用结果'
    }
    if (name === 'cccc_context_get') {
      const ctx = values[0]
      return '已读取团队进度' + (ctx?.tasks_version != null ? ' · 任务版本 ' + ctx.tasks_version : '')
    }
    if (part.images) return '共返回 ' + part.images + ' 张页图'
    if (name === 'add_annotation' && values[0]?.annotation_ids) return '已添加 ' + values[0].annotation_ids.length + ' 条批注'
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
      <small>{person(part.actor)}</small>{label}{page > 0 && <span>第 {page} 页</span>}
      <span className="tool-state">{active ? '执行中' : error ? '失败' : '完成'}</span><ChevronRight size={14}/>
    </summary>
    {open && <div className="tool-data">
      <b>输入</b><pre>{input}</pre><b>输出</b><pre>{output()}</pre>
      {name === 'view_resume' && !!part.images && <div className="tool-thumbs">{Array.from({length:part.images},(_,i) =>
        <a key={i} href={pageURL(version,page || i+1)} target="_blank" rel="noreferrer"><img alt={'第 '+ (page || i+1)+' 页原图'} src={pageURL(version,page || i+1)}/></a>)}</div>}
    </div>}
  </details>
}
