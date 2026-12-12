import { useEffect, useState } from 'react'
import { errorText, readEvents, RequestError, resumeRun, startRun } from './api'
import { isRunning, type Event, type Role, type Run, type Snapshot } from './types'

type Progress = {
  snapshot: Snapshot
  stages: Partial<Record<Role, 'active' | 'done'>>
  events: Event[]
  renders: number
  connection?: string
  fault?: string
}

function applyEvent(state: Progress, event: Event, seq: number): Progress {
  const snapshot = { ...state.snapshot, lastEventSeq: seq }
  const next = { ...state, events: [...state.events, event], snapshot }
  switch (event.type) {
    case 'STEP_STARTED':
    case 'STEP_FINISHED':
      next.stages = { ...state.stages, [event.stepName]: event.type === 'STEP_STARTED' ? 'active' : 'done' }
      if (isRunning(snapshot.status)) snapshot.status = 'running'
      break
    case 'CUSTOM':
      if (event.name === 'resume.rendered') next.renders++
      if (event.name === 'resume.finding') snapshot.findings = [...snapshot.findings, event.value]
      break
    case 'RUN_FINISHED':
      snapshot.status = 'succeeded'
      snapshot.scores = event.result?.scores
      snapshot.resultVersionId = event.result?.versionId
      break
    case 'RUN_ERROR':
      snapshot.status = event.code
      snapshot.errorMessage = event.message
      break
  }
  return next
}

const empty = { stages: {}, events: [], renders: 0 }

export function useRun(run: Run | undefined, documentId: string, isNew: boolean, settled: (snapshot: Snapshot) => void) {
  const [progress, setProgress] = useState<Progress>()
  const [attempt, setAttempt] = useState(0)
  const id = run?.id
  useEffect(() => {
    if (!run) { setProgress(undefined); return }
    const target = run
    const controller = new AbortController()
    const { signal } = controller
    let state: Progress = { ...empty, snapshot: { ...target, findings: [] } }
    setProgress(state)
    let cursor = 0
    let posted = !isNew
    let terminal = false
    function publish(next: Progress) {
      state = next
      if (!signal.aborted) setProgress(state)
    }
    function receive(event: Event, seq: number) {
      if (seq <= cursor) return
      cursor = seq
      terminal = event.type === 'RUN_FINISHED' || event.type === 'RUN_ERROR'
      publish(applyEvent(state, event, seq))
    }
    async function connect() {
      // Both live updates and history use the same ordered, persisted stream.
      for (let retry = 0; !signal.aborted; retry++) {
        try {
          const response = posted
            ? await resumeRun(target.id, cursor, signal)
            : await startRun(target, documentId, signal)
          posted = true
          publish({ ...state, connection: undefined })
          await readEvents(response, receive)
          if (!terminal) throw new Error('进度连接已中断')
        } catch (err) {
          if (signal.aborted) return
          if (!posted || retry >= 2 || (err instanceof RequestError && err.status < 500)) {
            publish({ ...state, connection: undefined, fault: errorText(err) })
            return
          }
          publish({ ...state, connection: '连接中断，正在恢复进度…' })
          await new Promise(resolve => window.setTimeout(resolve, 600 * (retry + 1)))
          continue
        }
        if (!signal.aborted && isRunning(target.status)) settled(state.snapshot)
        return
      }
    }
    void connect()
    return () => controller.abort()
  }, [id, documentId, attempt])
  const current = progress?.snapshot.id === id ? progress : undefined
  return { ...empty, ...current, reconnect: () => setAttempt(value => value + 1) }
}
