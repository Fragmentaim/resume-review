import type { Box, Finding, ReviewRole } from './types'

export type Annotation = {
  id: string; findingId: string; pageNo: number; box: Box; style: ReviewRole; text: string; advice: string;
  locationCount?: number;
}
export type AnnotationGroup = { frame: Annotation; marks: Annotation[] }

export function findingText(finding: Finding) {
  const data = finding.payload
  const match = finding.agent === 'job'
  const combined = !match && !data.suggestion ? data.problem?.match(/^(.*?[。！？；\n])\s*(建议.+)$/su) : undefined
  return {
    problem: match ? data.requirement : combined?.[1] ?? data.problem,
    suggestion: data.suggestion ?? combined?.[2].replace(/^建议[：:]?\s*/u, ''),
  }
}

export function findingLocations(finding: Finding) {
  return (finding.payload.locations ?? [])
    .map((location, index) => ({...location, id: finding.id + '-l' + index}))
    .sort((a, b) => a.pageNo - b.pageNo || a.bbox.y - b.bbox.y || a.bbox.x - b.bbox.x)
}

export function annotationsFor(findings: Finding[]): Annotation[] {
  return findings.flatMap(finding => {
    const data = finding.payload
    const {problem, suggestion} = findingText(finding)
    const shared = {findingId: finding.id, style: finding.agent, advice: suggestion || data.reason || problem || ''}
    const text = data.problem ?? ''
    if (data.locations?.length) return findingLocations(finding).map(location => ({
      ...shared, id: location.id, pageNo: location.pageNo, box: location.bbox, text, locationCount: data.locations?.length,
    }))
    if (data.bbox && data.pageNo) return [{...shared, id: finding.id, pageNo: data.pageNo, box: data.bbox, text}]
    return (data.evidence ?? []).flatMap((item, index) => item.bbox && item.pageNo ? [{
      ...shared, id: finding.id + '-e' + index, pageNo: item.pageNo, box: item.bbox, text: item.text,
      advice: shared.advice || item.text,
    }] : [])
  })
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
