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
    const x = point ? point.clientX - rect.left : el.clientWidth / 2
    const y = point ? point.clientY - rect.top : el.clientHeight / 2
    const left = (el.scrollLeft + x - Math.max(0, (100 - prev) * el.clientWidth / 200)) * next / prev - x
    const top = (el.scrollTop + y) * next / prev - y
    el.style.setProperty('--paper-width', next + '%')
    el.scrollTo(left, top)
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
