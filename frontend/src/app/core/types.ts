// Miroir de contracts/profile.v1.schema.json et des réponses de /api/v1/profile.

export type Origin = { type: 'DOCUMENT' | 'USER' | 'AGENT'; documentId?: string | null }

export type Identity = {
  firstName?: string | null
  lastName?: string | null
  email?: string | null
  phone?: string | null
  address?: string | null
  city?: string | null
  postalCode?: string | null
  department?: string | null
  linkedin?: string | null
  github?: string | null
  portfolio?: string | null
}

export type Education = {
  id?: string
  school?: string | null
  program?: string | null
  degree?: string | null
  degreeLevel?: string | null
  specialty?: string | null
  startDate?: string | null
  endDate?: string | null
  current?: boolean | null
  origin?: Origin | null
}

export type Certification = {
  id?: string
  name?: string | null
  issuer?: string | null
  date?: string | null
  origin?: Origin | null
}

export type Experience = {
  id?: string
  company?: string | null
  title?: string | null
  contractType?: string | null
  startDate?: string | null
  endDate?: string | null
  location?: string | null
  missions?: string[]
  achievements?: string[]
  technologies?: string[]
  origin?: Origin | null
}

export type Project = {
  id?: string
  name?: string | null
  description?: string | null
  technologies?: string[]
  role?: string | null
  results?: string | null
  url?: string | null
  origin?: Origin | null
}

export type Skill = {
  id?: string
  name?: string | null
  category?: string | null
  level?: string | null
  evidence?: string[]
  origin?: Origin | null
}

export type Language = { id?: string; name?: string | null; level?: string | null; origin?: Origin | null }

export type Preferences = {
  rhythm?: string | null
  startDate?: string | null
  durationMonths?: number | null
  locations?: string[]
  remote?: string | null
}

export type ProfileData = {
  identity: Identity
  education: Education[]
  certifications: Certification[]
  experiences: Experience[]
  projects: Project[]
  skills: Skill[]
  languages: Language[]
  preferences: Preferences
}

export type Check = { key: string; section: string; message: string }

export type VersionedProfile = { data: ProfileData; version: number; checks: Check[] }

export type DocumentKind = 'SOURCE' | 'PHOTO'

export type ProfileDocument = {
  id: string
  kind: DocumentKind
  version: number
  filename: string
  mediaType: string
  sizeBytes: number
  active: boolean
  uploadedAt: string
  extractionStatus: 'PENDING' | 'DONE' | 'FAILED' | null
  extractionError: string | null
}

export type Extraction = {
  status: 'PENDING' | 'DONE' | 'FAILED'
  error: string | null
  draft: ProfileData | null
  questions: string[]
}

export type Question = { id: string; documentId: string | null; question: string; status: 'OPEN' | 'DONE' | 'DISMISSED' }

export const LIST_SECTIONS = ['education', 'certifications', 'experiences', 'projects', 'skills', 'languages'] as const
export type ListSection = (typeof LIST_SECTIONS)[number]
export type Section = ListSection | 'identity' | 'preferences'

export function emptyProfile(): ProfileData {
  return {
    identity: {},
    education: [],
    certifications: [],
    experiences: [],
    projects: [],
    skills: [],
    languages: [],
    preferences: { locations: [] },
  }
}
