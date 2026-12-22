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
  if (init?.method && init.method !== 'GET') {
    const token = () => document.cookie.match(/(?:^|; *)XSRF-TOKEN=([^;]+)/)?.[1]
    if (!token()) await check(await fetch('/api/auth/csrf'))
    const headers = new Headers(init.headers)
    headers.set('X-XSRF-TOKEN', token() ?? '')
    init = { ...init, headers }
  }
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

export const errorText = (err: unknown) => err instanceof Error ? err.message : '操作暂时无法完成，请重试'
