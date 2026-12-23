import type { Role } from './types'

const palette = {
  advisor: ['#dae6ff', '#304f98', '#272838', '#ffcfad'],
  editor: ['#d5f3e8', '#147464', '#392e30', '#f3bc93'],
  designer: ['#ffe3d4', '#c55539', '#8c3927', '#ffdbbc'],
  reviewer: ['#e8e0ff', '#6653ac', '#454059', '#f4bd98'],
  user: ['#eceef2', '#526075', '#293044', '#ffcdab'],
}

export function Avatar({who}: {who: Role | 'user'}) {
  const [bg, shirt, hair, skin] = palette[who] ?? palette.user
  return <svg className="portrait" aria-hidden="true" viewBox="0 0 40 40">
    <rect width="40" height="40" rx="20" fill={bg}/>
    {who === 'designer' && <path d="M8 29Q3 5 20 5T32 30Z" fill={hair}/>}
    <path d="M4 41Q6 30 20 30T36 41" fill={shirt}/>
    <path d="M17 27v4q3 5 6 0v-4" fill={skin}/>
    <path d="M11 17Q10 7 20 7T29 17Q34 16 30 22L29 22Q28 30 20 30T11 22Q6 18 11 17" fill={skin}/>
    <path fill={hair} d={who === 'designer' ? 'M9 22Q6 5 20 5T30 22L27 15Q20 16 17 10Q16 16 11 17Z'
      : who === 'editor' ? 'M10 20Q5 13 10 10Q9 6 15 7Q18 2 23 6Q31 4 30 12Q34 14 29 20L27 13Q22 16 15 13L12 15Z'
      : who === 'reviewer' ? 'M10 20L9 11Q9 6 16 6L28 5L26 8Q34 9 29 20L27 13L13 13Z'
      : 'M11 20Q6 15 10 10L8 9Q22 0 27 8Q33 9 29 20L26 12Q20 17 13 15Z'}/>
    <g fill="#352733"><circle cx="16" cy="20" r="1"/><circle cx="24" cy="20" r="1"/></g>
    <g fill="none" stroke="#47303a" strokeWidth="1.15" strokeLinecap="round">
      {(who === 'reviewer' || who === 'advisor') && <><circle cx="15.5" cy="20" r="3.5"/><circle cx="24.5" cy="20" r="3.5"/><path d="M19 20h2"/></>}
      <path d="M18 25q2 2 4 0"/>
    </g>
    {who === 'designer' && <path d="M11 12l3-3" stroke="#ffd55c" strokeWidth="2" strokeLinecap="round"/>}
  </svg>
}
