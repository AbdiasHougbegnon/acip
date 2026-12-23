import { HttpClient } from '@angular/common/http'
import { Injectable, inject } from '@angular/core'
import { firstValueFrom } from 'rxjs'

import type { ContractKind } from './contracts'

export type OfferStatus = 'ANALYZING' | 'ANALYZED' | 'FAILED'

export type OfferSummary = {
  id: string
  source: 'TEXT' | 'FILE' | 'URL'
  url: string | null
  title: string | null
  company: string | null
  location: string | null
  status: OfferStatus
  analysisError: string | null
  createdAt: string
  matchStatus: MatchStatus | null
  fit: number | null
  priority: Priority | null
  contract: ContractKind
}

export type MatchStatus = 'NO_PROFILE' | 'COMPUTING' | 'DONE' | 'FAILED'
export type Priority = 'HAUTE' | 'MOYENNE' | 'BASSE'
export type Level = 'EXACT' | 'PARTIEL' | 'INDIRECT' | 'ABSENT' | 'INCONNU'

export type Evidence = { section: string; id: string | null; label: string; text?: string }

export type MatrixRow = {
  requirement: string
  category: string | null
  mandatory: boolean
  importance: number
  terms: string[]
  found: string[]
  evidence: Evidence[]
  method: 'termes' | 'sens' | 'niveau' | null
  level: Level
  similarity?: number
}

export type Condition = { key: string; label: string; offer: string | null; profile: string | null; status: 'OK' | 'A_VERIFIER' | 'INCOMPATIBLE' | 'INCONNU' }

export type MatchResult = {
  matrix: MatrixRow[]
  keywords: { term: string; weight: number; mandatory: boolean; found: boolean }[]
  conditions: Condition[]
  scores: {
    fit: number | null
    requirementCoverage: number | null
    keywordCoverage: number | null
    conditions: number | null
    weights: Record<string, number>
    levels: Record<Level, number>
  }
  blocking: string[]
  toAdd: string[]
  priority: Priority
  summary: { strengths: string[]; gaps: string[]; missingKeywords: string[] }
}

export type Match = {
  status: MatchStatus
  fit: number | null
  priority: Priority | null
  stale: boolean
  result: MatchResult | null
  error: string | null
}

export type Requirement = { text: string; category: string; mandatory: boolean; importance: number }
export type Keyword = { term: string; weight: number; mandatory: boolean }

export type OfferAnalysis = {
  title: string | null
  company: string | null
  location: string | null
  contractType: string | null
  rhythm: string | null
  startDate: string | null
  durationMonths: number | null
  remote: string | null
  educationLevel: string | null
  profileSummary: string | null
  missions: string[]
  requirements: Requirement[]
  keywords: Keyword[]
  eliminatory: string[]
}

export type OfferDetail = {
  offer: OfferSummary
  originalFilename: string | null
  text: string
  analysis: OfferAnalysis | null
  match: Match | null
}

export type CvStatus = 'GENERATING' | 'EVALUATING' | 'OPTIMIZING' | 'READY' | 'FAILED'
export type AtsFailure = { reason: string; correctable: boolean; hint: string; section: string | null; terms: string[] }
export type AtsTest = {
  id: string
  name: string
  score: number
  threshold: number
  passed: boolean
  applicable: boolean
  details: string
  failures: AtsFailure[]
}
export type AtsReport = {
  tests: AtsTest[]
  passed: number
  applicable: number
  score: number | null
  correctable: AtsFailure[]
  disclaimer: string
}
export type CvCheck = { level: 'ATTENTION'; where: string; message: string }
export type CvAdded = { kind: 'COMPETENCE' | 'MISSION'; text: string; where: string; terms?: string[] }
export type CvContent = {
  title: string
  summary: string
  added: CvAdded[]
  checks: CvCheck[]
  keywords: { covered: string[]; missing: string[] }
  letter?: CoverLetter
}
export type CoverLetter = {
  subject: string
  salutation: string
  paragraphs: string[]
  closing: string
  words: number
  checks: CvCheck[]
}
export type PrepGroup = 'IMPERATIF' | 'APPROFONDIR' | 'COMPLEMENTAIRE'
export type Prerequisite = {
  key: string
  name: string
  description: string | null
  group: PrepGroup
  importance: string
  expectedLevel: string
  candidateLevel: string
  gap: string
  priority: string
  resources: { label: string; url: string }[]
  done: boolean
}
export type Prerequisites = {
  offerId: string
  cvVersion: number | null
  total: number
  done: number
  progress: number
  items: Prerequisite[]
}
export type CvVersion = {
  id: string
  offerId: string
  version: number
  status: CvStatus
  profileVersion: number
  cycle: number
  bestCycle: number | null
  report: AtsReport | null
  atsPassed: number | null
  atsApplicable: number | null
  atsScore: number | null
  cv: CvContent | null
  error: string | null
  createdAt: string
  lab: boolean
}

@Injectable({ providedIn: 'root' })
export class OffersApi {
  private readonly http = inject(HttpClient)
  private readonly base = '/api/v1/offers'

  list(): Promise<OfferSummary[]> {
    return firstValueFrom(this.http.get<OfferSummary[]>(this.base))
  }

  detail(id: string): Promise<OfferDetail> {
    return firstValueFrom(this.http.get<OfferDetail>(`${this.base}/${id}`))
  }

  importText(text: string): Promise<OfferSummary> {
    return firstValueFrom(this.http.post<OfferSummary>(this.base, { text }))
  }

  importUrl(url: string): Promise<OfferSummary> {
    return firstValueFrom(this.http.post<OfferSummary>(this.base, { url }))
  }

  importFile(file: File): Promise<OfferSummary> {
    const form = new FormData()
    form.append('file', file)
    return firstValueFrom(this.http.post<OfferSummary>(`${this.base}/file`, form))
  }

  reanalyze(id: string): Promise<OfferSummary> {
    return firstValueFrom(this.http.post<OfferSummary>(`${this.base}/${id}/reanalyze`, null))
  }

  cvVersions(offerId: string): Promise<CvVersion[]> {
    return firstValueFrom(this.http.get<CvVersion[]>(`${this.base}/${offerId}/cv`))
  }

  generateCv(offerId: string, lab = false): Promise<CvVersion> {
    return firstValueFrom(this.http.post<CvVersion>(`${this.base}/${offerId}/cv${lab ? '?lab=true' : ''}`, null))
  }

  cvFile(cvId: string, format: 'pdf' | 'docx', photo: boolean, download = true): string {
    return `/api/v1/cv/${cvId}/${format}?photo=${photo}${format === 'pdf' ? `&download=${download}` : ''}`
  }

  prerequisites(offerId: string): Promise<Prerequisites> {
    return firstValueFrom(this.http.get<Prerequisites>(`${this.base}/${offerId}/prerequisites`))
  }

  markPrerequisite(offerId: string, key: string, done: boolean): Promise<Prerequisites> {
    return firstValueFrom(this.http.put<Prerequisites>(`${this.base}/${offerId}/prerequisites`, { key, done }))
  }

  reportFile(cvId: string): string {
    return `/api/v1/cv/${cvId}/report/pdf`
  }

  letterFile(cvId: string, format: 'pdf' | 'docx'): string {
    return `/api/v1/cv/${cvId}/letter/${format}${format === 'pdf' ? '?download=true' : ''}`
  }

  delete(id: string): Promise<void> {
    return firstValueFrom(this.http.delete<void>(`${this.base}/${id}`))
  }
}
