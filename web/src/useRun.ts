import { useEffect, useState } from 'react'
import { api, errorText, readEvents, RequestError, resumeRun, startRun } from './api'
import { isRunning, type Event, type Role, type Run, type Snapshot } from './types'

type Stage = 'active' | 'done'
type Progress = { snapshot?: Snapshot; stages: Partial<Record<Role, Stage>>; renders: number; connection?: string; fault?: string }

function wait(ms: number, signal: AbortSignal) {
  return new Promise<void>(resolve => {
    const clear = () => { window.clearTimeout(timer); signal.removeEventListener('abort', clear); resolve() }
    const timer = window.setTimeout(clear, ms)
    signal.addEventListener('abort', clear, { once: true })
  })
}

export function useRun(run: Run | undefined, documentId: string, isNew: boolean, settled: (snapshot: Snapshot) => void) {
  const [progress, setProgress] = useState<Progress>({ stages: {}, renders: 0 })
  const [attempt, setAttempt] = useState(0)
  const id = run?.id
  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    setProgress({ snapshot: run && { ...run, findings: [] }, stages: {}, renders: 0 })
    if (!run) return () => controller.abort()
    const target = run
    let cursor = 0
    let terminal = false
    let posted = false
    const update = (change: (state: Progress) => Progress) => {
      if (!signal.aborted) setProgress(old => change(old))
    }
    const receive = (event: Event, seq: number) => {
      if (seq <= cursor) return
      cursor = seq
      if (event.type === 'RUN_FINISHED' || event.type === 'RUN_ERROR') terminal = true
      update(state => {
        const current = state.snapshot
        if (!current) return state
        switch (event.type) {
          case 'RUN_STARTED': return { ...state, snapshot: { ...current, status: isRunning(current.status) ? 'running' : current.status } }
          case 'STEP_STARTED':
          case 'STEP_FINISHED': return { ...state, stages: { ...state.stages, [event.stepName]: event.type === 'STEP_FINISHED' ? 'done' : 'active' } }
          case 'CUSTOM':
            if (event.name === 'resume.rendered') return { ...state, renders: state.renders + 1 }
            if (current.findings.some(item => item.id === event.value.id)) return state
            return { ...state, snapshot: { ...current, findings: [...current.findings, event.value] } }
          case 'RUN_FINISHED': return { ...state, snapshot: { ...current, status: 'succeeded', scores: event.result?.scores, resultVersionId: event.result?.versionId } }
          case 'RUN_ERROR': return { ...state, snapshot: { ...current, status: 'failed', errorMessage: event.message } }
        }
      })
    }
    async function snapshot() {
      return api<Snapshot>('/runs/' + target.id, { signal })
    }
    async function connect() {
      if (!isNew) {
        const initial = await snapshot()
        update(state => ({ ...state, snapshot: initial }))
        if (!isRunning(initial.status)) return
        // Replay step events too. Finding IDs deduplicate items already in the snapshot.
      }
      let lastError: unknown
      for (let retry = 0; retry < 5 && !signal.aborted; retry++) {
        try {
          const response = isNew && !posted
            ? await startRun(target, documentId, signal)
            : await resumeRun(target.id, cursor, signal)
          posted = true
          update(state => ({ ...state, connection: undefined }))
          terminal = false
          await readEvents(response, receive)
          if (signal.aborted) return
          const final = await snapshot()
          update(state => ({ ...state, snapshot: final }))
          if (terminal || !isRunning(final.status)) { settled(final); return }
        } catch (err) {
          if (signal.aborted) return
          if (err instanceof RequestError && err.status < 500 && err.status !== 429) throw err
          lastError = err
        }
        update(state => ({ ...state, connection: '连接中断，正在恢复进度…' }))
        await wait(350 * (retry + 1), signal)
      }
      if (!signal.aborted) throw lastError ?? new Error('进度连接未恢复，请重连')
    }
    connect().catch((err: unknown) => update(state => ({
      ...state, fault: errorText(err), connection: undefined,
    })))
    return () => controller.abort()
  }, [id, isNew, documentId, attempt])
  return { ...progress, reconnect: () => setAttempt(value => value + 1) }
}
