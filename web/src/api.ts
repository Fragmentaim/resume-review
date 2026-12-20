import type { Event, Role, Run } from './types'

export class RequestError extends Error {
  status: number
  constructor(message: string, status: number) {
    super(message)
    this.status = status
  }
}

async function check(response: Response) {
  if (response.ok) return response
  const body = await response.json().catch(() => null)
  throw new RequestError(body?.error?.message ?? '请求未完成，请稍后重试', response.status)
}

export async function api<T>(route: string, init?: RequestInit): Promise<T> {
  const response = await check(await fetch('/api' + route, init))
  if (response.status === 204) return undefined as T
  return response.json() as Promise<T>
}

export const json = (method: string, body: unknown): RequestInit => ({
  method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
})

export function fileURL(id: string, page?: number, download?: 'original' | 'pdf' | 'html' | 'png') {
  const args = new URLSearchParams()
  if (page) args.set('pageNo', String(page))
  if (download === 'html') args.set('format', download)
  else if (download) args.set(download === 'original' ? 'original' : 'download', '1')
  return '/api/versions/' + id + '/file' + (args.size ? '?' + args.toString() : '')
}

export function startRun(run: Run, documentId: string, signal: AbortSignal) {
  const forwardedProps = run.kind === 'review'
    ? { versionId: run.versionId, reviewContext: run.reviewContext ?? '' }
    : { sourceReviewRunId: run.sourceReviewRunId }
  return fetch('/api/' + (run.kind === 'review' ? 'reviews' : 'drafts') + '/run', {
    ...json('POST', { threadId: documentId, runId: run.id, state: {}, messages: [], tools: [], context: [], forwardedProps }),
    signal,
  }).then(check)
}

export function resumeRun(id: string, after: number, signal: AbortSignal) {
  return fetch('/api/runs/' + id + '/events?after=' + after, { signal }).then(check)
}

export async function readEvents(response: Response, receiver: (event: Event, id: number) => void, preview: (text: Partial<Record<Role, string>>) => void) {
  if (!response.body) throw new Error('浏览器无法读取评审进度')
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader()
  let pending = ''
  try {
    for (;;) {
      const { value, done } = await reader.read()
      if (done) return
      pending += value
      const frames = pending.split(/\r?\n\r?\n/)
      pending = frames.pop() ?? ''
      for (const frame of frames) {
        let id = 0
        const data: string[] = []
        for (const line of frame.split(/\r?\n/)) {
          if (line.startsWith('id:')) id = Number(line.slice(3).trim())
          if (line.startsWith('data:')) data.push(line.slice(5).trimStart())
        }
        if (frame.startsWith('event: preview')) preview(JSON.parse(data.join('\n')) ?? {})
        else if (data.length && id > 0) receiver(JSON.parse(data.join('\n')) as Event, id)
      }
    }
  } finally {
    reader.releaseLock()
  }
}

export const errorText = (err: unknown) => err instanceof Error ? err.message : '操作暂时无法完成，请重试'
