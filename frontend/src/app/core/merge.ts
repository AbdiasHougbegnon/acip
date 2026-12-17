import type { ListSection, ProfileData, Section } from './types'

/** Clé de comparaison : minuscules, sans accents, sans ponctuation. « Démo S.A.S » = « demo sas ». */
export function fold(value: string | null | undefined): string {
  return (value ?? '')
    .normalize('NFKD')
    .replace(/\p{M}/gu, '')
    .toLowerCase()
    .replace(/[^\p{L}\p{N}]+/gu, '')
}

type Keyed = Record<string, unknown>

/** Ce qui identifie un élément d'une liste, pour ne pas l'ajouter deux fois. */
const KEYS: Record<ListSection, (item: Keyed) => string> = {
  education: (e) => fold(`${e['school'] ?? ''}|${e['degree'] ?? e['program'] ?? ''}`),
  certifications: (c) => fold(String(c['name'] ?? '')),
  experiences: (e) => fold(`${e['company'] ?? ''}|${e['startDate'] ?? ''}`),
  projects: (p) => fold(String(p['name'] ?? '')),
  skills: (s) => fold(String(s['name'] ?? '')),
  languages: (l) => fold(String(l['name'] ?? '')),
}

export type MergeReport = { added: number; filled: number }

/**
 * Reprend une section du brouillon extrait dans le profil, sans rien écraser de ce que tu as saisi :
 * les éléments absents sont ajoutés, les champs vides sont remplis, le reste est laissé tel quel.
 */
export function mergeSection(current: ProfileData, draft: ProfileData, section: Section): [ProfileData, MergeReport] {
  if (section === 'identity' || section === 'preferences') {
    const target = { ...(current[section] as Keyed) }
    let filled = 0
    for (const [key, value] of Object.entries(draft[section] as Keyed)) {
      const existing = target[key]
      const empty = existing === null || existing === undefined || existing === '' || (Array.isArray(existing) && existing.length === 0)
      const meaningful = value !== null && value !== undefined && value !== '' && !(Array.isArray(value) && value.length === 0)
      if (empty && meaningful) {
        target[key] = value
        filled++
      }
    }
    return [{ ...current, [section]: target }, { added: 0, filled }]
  }
  const key = KEYS[section]
  const existing = current[section] as Keyed[]
  const known = new Set(existing.map(key))
  const additions = (draft[section] as Keyed[]).filter((item) => {
    const k = key(item)
    if (k === '' || known.has(k)) return false
    known.add(k)
    return true
  })
  return [{ ...current, [section]: [...existing, ...additions] }, { added: additions.length, filled: 0 }]
}

export function mergeAll(current: ProfileData, draft: ProfileData): [ProfileData, MergeReport] {
  const sections: Section[] = ['identity', 'education', 'certifications', 'experiences', 'projects', 'skills', 'languages', 'preferences']
  return sections.reduce<[ProfileData, MergeReport]>(
    ([profile, total], section) => {
      const [next, report] = mergeSection(profile, draft, section)
      return [next, { added: total.added + report.added, filled: total.filled + report.filled }]
    },
    [current, { added: 0, filled: 0 }],
  )
}
