import { useLayoutEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import type { AnnotationGroup } from './annotations'
import { roleLabel } from './types'

const clamp = (value: number, min: number, max: number) => Math.max(min, Math.min(value, max))

export function AnnotationPopover({id, group, anchor, hold, release}: {
  id: string; group: AnnotationGroup; anchor: HTMLElement; hold: () => void; release: () => void;
}) {
  const panel = useRef<HTMLDivElement>(null)
  const [position, setPosition] = useState<{left: number; top: number}>()
  useLayoutEffect(() => {
    const box = anchor.getBoundingClientRect()
    if (!panel.current) return
    const {width, height} = panel.current.getBoundingClientRect()
    const viewportWidth = document.documentElement.clientWidth
    const viewportHeight = document.documentElement.clientHeight
    const inset = 10
    const gap = 8
    const canUseRight = box.right + gap + width <= viewportWidth - inset
    const canUseLeft = box.left - gap - width >= inset
    const beside = canUseRight || canUseLeft
    const left = canUseRight ? box.right + gap : canUseLeft ? box.left - gap - width : box.left
    const top = beside ? box.top : box.bottom + gap + height <= viewportHeight - inset ? box.bottom + gap : box.top - gap - height
    setPosition({
      left: clamp(left, inset, viewportWidth - width - inset),
      top: clamp(top, inset, viewportHeight - height - inset),
    })
  }, [anchor, group])
  const findings = [...new Map(group.marks.map(mark => [mark.findingId, mark])).values()]
  return createPortal(
    <div id={id} ref={panel} className="annotation-popover" role="tooltip"
      style={position ?? {left: 0, top: 0, visibility: 'hidden'}}
      onPointerEnter={hold} onPointerLeave={release}>
      {findings.map(mark => <div key={mark.findingId} className={'annotation-advice review-tone-' + mark.style}>
        <strong><span className="review-swatch" aria-hidden="true" />{roleLabel[mark.style]}
          {(mark.locationCount ?? 0) > 1 && <span className="annotation-location-count">共 {mark.locationCount} 处</span>}
        </strong>
        <p>{mark.advice || mark.text}</p>
      </div>)}
    </div>,
    document.body,
  )
}
