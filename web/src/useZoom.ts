import { useEffect, useRef, useState, type RefObject } from 'react'

type Gesture = MouseEvent & {scale: number}

export function useZoom(pane: RefObject<HTMLDivElement | null>, view: string) {
  const [zoom, setZoom] = useState(100)
  const scale = useRef(100)

  function change(value: number, point?: MouseEvent) {
    const el = pane.current
    const next = Math.min(300, Math.max(50, Math.round(value)))
    const prev = scale.current
    if (!el || next === prev) return
    const rect = el.getBoundingClientRect()
    const x = point?.clientX ?? rect.left + el.clientWidth / 2
    const y = point?.clientY ?? rect.top + el.clientHeight / 2
    const paper = el.firstElementChild!
    const before = paper.getBoundingClientRect()
    el.style.setProperty('--paper-width', next + '%')
    const after = paper.getBoundingClientRect()
    const ratio = after.width / before.width
    el.scrollBy(after.left + (x - before.left) * ratio - x,
      after.top + (y - before.top) * ratio - y)
    scale.current = next
    setZoom(next)
  }

  useEffect(() => {
    const el = pane.current
    if (!el) return
    scale.current = 100
    setZoom(100)
    let initial = 100
    function wheel(e: WheelEvent) {
      const pinch = e.ctrlKey || e.metaKey
      const notch = !e.deltaX && (e.deltaMode === 1 || (e.deltaMode === 0 && [100, 120].includes(Math.abs(e.deltaY))))
      if (!pinch && !notch) return
      e.preventDefault()
      change(pinch ? scale.current * Math.exp(-e.deltaY * 0.01) : scale.current - Math.sign(e.deltaY) * 10, e)
    }
    function gesture(e: Event) {
      e.preventDefault()
      if (e.type === 'gesturestart') initial = scale.current
      else change(initial * (e as Gesture).scale, e as Gesture)
    }
    el.addEventListener('wheel', wheel, {passive:false})
    el.addEventListener('gesturestart', gesture)
    el.addEventListener('gesturechange', gesture)
    return () => {
      el.removeEventListener('wheel', wheel)
      el.removeEventListener('gesturestart', gesture)
      el.removeEventListener('gesturechange', gesture)
    }
  }, [pane, view])
  return {zoom, change}
}

export function usePan(pane: RefObject<HTMLDivElement | null>, view: string) {
  useEffect(() => {
    if (!pane.current) return
    const el = pane.current
    let start: {id: number; x: number; y: number} | undefined
    function down(e: PointerEvent) {
      if (e.pointerType === 'touch' || e.button !== 0) return
      start = {id:e.pointerId, x:e.clientX + el.scrollLeft, y:e.clientY + el.scrollTop}
    }
    function move(e: PointerEvent) {
      if (start?.id !== e.pointerId || !(e.buttons & 1)) return
      const x = start.x - e.clientX
      const y = start.y - e.clientY
      if (!el.hasPointerCapture(e.pointerId)) {
        if (Math.hypot(x-el.scrollLeft,y-el.scrollTop) < 5) return
        el.setPointerCapture(e.pointerId)
      }
      el.scrollTo(x,y)
    }
    el.addEventListener('pointerdown',down)
    el.addEventListener('pointermove',move)
    return () => {
      el.removeEventListener('pointerdown',down)
      el.removeEventListener('pointermove',move)
    }
  }, [pane,view])
}
