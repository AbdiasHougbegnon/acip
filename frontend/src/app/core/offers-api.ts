import { HttpClient } from '@angular/common/http'
import { Injectable, inject } from '@angular/core'
import { firstValueFrom } from 'rxjs'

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

export type OfferDetail = { offer: OfferSummary; originalFilename: string | null; text: string; analysis: OfferAnalysis | null }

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

  delete(id: string): Promise<void> {
    return firstValueFrom(this.http.delete<void>(`${this.base}/${id}`))
  }
}
