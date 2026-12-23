import type { Box, Quad, ReviewRole } from './types'

export type Annotation = {
  id: string; annotationId: string; pageNo: number; box: Box; quad: Quad; style: ReviewRole; text: string;
  locationCount?: number;
}
export type AnnotationGroup = { frame: Annotation; marks: Annotation[] }

export function bounds(quad: Quad): Box {
  const xs = quad.map(point => point[0])
  const ys = quad.map(point => point[1])
  const x = Math.min(...xs), y = Math.min(...ys)
  return { x, y, width: Math.max(...xs) - x, height: Math.max(...ys) - y }
}

function contains(outer: Box, inner: Box) {
  const tolerance = .0001
  return outer.x <= inner.x + tolerance && outer.y <= inner.y + tolerance &&
    outer.x + outer.width + tolerance >= inner.x + inner.width &&
    outer.y + outer.height + tolerance >= inner.y + inner.height
}

export function groupAnnotations(annotations: Annotation[]) {
  const pages = new Map<number, AnnotationGroup[]>()
  // Consider larger boxes first so that one shared outline covers every contained mark.
  const ordered = [...annotations].sort((a, b) => b.box.width * b.box.height - a.box.width * a.box.height)
  for (const mark of ordered) {
    let groups = pages.get(mark.pageNo)
    if (!groups) {
      groups = []
      pages.set(mark.pageNo, groups)
    }
    const group = groups.find(item => contains(item.frame.box, mark.box))
    if (group) group.marks.push(mark)
    else groups.push({frame: mark, marks: [mark]})
  }
  for (const groups of pages.values()) {
    groups.sort((a, b) => a.frame.box.y - b.frame.box.y || a.frame.box.x - b.frame.box.x)
  }
  return pages
}
