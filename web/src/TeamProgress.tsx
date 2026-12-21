import { Check, ChevronDown, Circle, Clock3, LoaderCircle } from 'lucide-react'
import { roleLabel, type Role } from './types'
import { Avatar } from './Avatar'

export type Task = {
  id: string
  title: string
  assignee: Role | ''
  status: 'planned' | 'active' | 'done' | 'archived'
  waiting_on?: string
  open_blocked_by?: string[]
}

function stage(task: Task) {
  if (task.status === 'done') return '已完成'
  if (task.waiting_on === 'user') return '等你确认'
  if (task.open_blocked_by?.length) return '等待前置任务'
  if (task.waiting_on === 'actor' || task.waiting_on === 'external') return '等待中'
  return task.status === 'active' ? '进行中' : '待开始'
}

export function TeamProgress({tasks}: {tasks: Task[]}) {
  const current = tasks.filter(t => t.status !== 'archived')
  if (!current.length) return null
  const done = current.filter(t => t.status === 'done').length
  return <details className="team-progress" name="team-info">
    <summary>
      团队任务
      <span className="progress-ring" aria-label={'已完成 '+done+' 项，共 '+current.length+' 项'} style={{background:'conic-gradient(#2677e3 '+done/current.length*100+'%, #e6e9ef 0)'}}/>
      <ChevronDown size={14}/>
    </summary>
    <ul>{current.map(task => {
      const label = stage(task)
      const Icon = label === '已完成' ? Check : label === '进行中' ? LoaderCircle : label === '待开始' ? Circle : Clock3
      return <li key={task.id}>
        {task.assignee && roleLabel[task.assignee] && <Avatar who={task.assignee}/>}
        <div><strong>{task.title}</strong><small>{task.assignee && roleLabel[task.assignee] || '待分配'}</small></div>
        <span data-stage={label}><Icon size={14}/>{label}</span>
      </li>
    })}</ul>
  </details>
}
