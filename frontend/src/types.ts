export type User = { id: string; email: string; role: 'admin' | 'user'; enabled: boolean; createdAt: string }
export type Doc = { id: string; currentVersionId: string; title: string; updatedAt: string; createdAt: string }
export type DocSummary = Doc & { versionCount: number }
export type Page = { pageNo: number; width: number; height: number; ocrStatus: Status }
export type Version = { id: string; documentId: string; versionNo: number; parentVersionId?: string; source: 'ai' | 'upload'; originalName?: string; name: string; pages?: Page[]; createdAt: string }
export const roleLabel = {advisor: '简历顾问', editor: '编辑师', designer: '设计师', reviewer: '审查员'}
export type Role = keyof typeof roleLabel
export const reviewRoles = ['editor', 'designer'] as const
export type ReviewRole = typeof reviewRoles[number]
export type ReviewFilter = ReviewRole | 'all'
export type Status = 'queued' | 'processing' | 'succeeded' | 'failed'
export type Box = { x: number; y: number; width: number; height: number }
export type Quad = [number, number][]
export type Location = { pageNo: number; quad: Quad }
export type Detail = Doc & { versions: Version[] }
export type Result<T> = { items: T[]; total: number }
export const isRunning = (status?: Status) => status === 'processing' || status === 'queued'
export const timestamp = (value: string, precise = false) => new Intl.DateTimeFormat('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: precise ? '2-digit' : undefined, hour12: false }).format(new Date(value))
export const vlabel = (version?: Version) => version ? 'V' + version.versionNo : '—'
