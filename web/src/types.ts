export type User = { id: string; email: string; role: 'admin' | 'user'; enabled: boolean; createdAt: string }
export type Doc = { id: string; title: string; updatedAt: string; createdAt: string }
export type DocSummary = Doc & { latestVersionId: string; versionCount: number }
export type Page = { pageNo: number; width: number; height: number; ocrStatus: 'queued' | 'running' | 'succeeded' | 'failed' }
export type Version = { id: string; documentId: string; versionNo: number; parentVersionId?: string; source: 'ai' | 'upload'; originalName?: string; generatedByRunId?: string; pages?: Page[]; createdAt: string }
export type Role = 'layout' | 'content' | 'job' | 'revision'
export type ReviewRole = Exclude<Role, 'revision'>
export type ReviewFilter = ReviewRole | 'all'
export const reviewRoles = ['layout', 'content', 'job'] as const
export type Status = 'queued' | 'running' | 'succeeded' | 'failed' | 'interrupted'
export type Scores = { layout: number; content: number; jobMatch?: number; hasJD: boolean }
export type Run = {
  id: string; versionId: string; kind: 'review' | 'revise'; status: Status; scores?: Scores;
  reviewContext?: string; sourceReviewRunId?: string; resultVersionId?: string; lastEventSeq: number;
  errorMessage?: string; createdAt: string; startedAt?: string; finishedAt?: string
}
export type Box = { x: number; y: number; width: number; height: number }
export type Quad = [number, number][]
export type FindingLocation = { blockId: string; pageNo: number; quad: Quad }
export type Evidence = { text: string } & (({ source: 'resume' } & FindingLocation) | { source: 'review_context' })
export type Finding = { id: string; agent: Exclude<Role, 'revision'>; payload: {
  pageNo?: number; bbox?: Box; locations?: FindingLocation[]; priority?: 'high' | 'normal'; problem?: string; deductPoints?: number;
  suggestion?: string; requirement?: string; kind?: 'gate' | 'required' | 'standard' | 'preferred';
  status?: 'met' | 'partial' | 'unknown' | 'unmet'; reason?: string; evidence?: Evidence[]
}}
export type Snapshot = Run & { findings: Finding[] }
export type Detail = Doc & { versions: Version[]; runs: Run[] }
export type Activity = {
  agent: Role; kind: 'message' | 'tool_started' | 'tool_finished' | 'model_error'
  text?: string; model?: string; tool?: string; callId?: string; arguments?: Record<string, unknown>
  result?: Record<string, unknown>; error?: string; durationMs?: number
}
export type Event = { timestamp: number } & (
  | { type: 'RUN_STARTED'; runId: string; threadId: string }
  | { type: 'STEP_STARTED' | 'STEP_FINISHED'; stepName: Role }
  | { type: 'CUSTOM'; name: 'resume.finding'; value: Finding }
  | { type: 'CUSTOM'; name: 'resume.activity'; value: Activity }
  | { type: 'CUSTOM'; name: 'resume.rendered'; value: { pageCount: number } }
  | { type: 'RUN_FINISHED'; result?: { scores?: Scores; versionId?: string; versionNo?: number } }
  | { type: 'RUN_ERROR'; message: string; code: 'failed' | 'interrupted' }
)
export type Call = { id: string; runId: string; agent: Role; model: string; provider: string; status: 'running' | 'succeeded' | 'failed'; startedAt: string; latencyMs: number; errorCode?: string; errorMessage?: string }
export type Result<T> = { items: T[]; total: number }

export const roleLabel: Record<Role, string> = { layout: '排版审阅', content: '内容审阅', job: '岗位匹配', revision: '改稿' }
export const statusLabel: Record<Status, string> = { queued: '等待开始', running: '运行中', succeeded: '已完成', failed: '失败', interrupted: '已中断' }
export const isRunning = (status?: Status) => status === 'running' || status === 'queued'
export const timestamp = (value: string, precise = false) => new Intl.DateTimeFormat('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: precise ? '2-digit' : undefined, hour12: false }).format(new Date(value))
export const vlabel = (version?: Version) => version ? 'V' + version.versionNo : '—'
