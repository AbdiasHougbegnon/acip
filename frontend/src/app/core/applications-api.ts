import { HttpClient } from '@angular/common/http'
import { Injectable, inject } from '@angular/core'
import { firstValueFrom } from 'rxjs'

import type { ContractKind } from './contracts'

export type ApplicationStatus =
  | 'PENDING_APPROVAL'
  | 'ON_HOLD'
  | 'APPROVED'
  | 'REJECTED'
  | 'CORRECTION_REQUESTED'
  | 'EXPIRED'
  | 'SUBMITTED'
  | 'REPLIED'
  | 'INTERVIEW'
  | 'CLOSED'

export type Application = {
  id: string
  offerId: string
  cvVersionId: string
  status: ApplicationStatus
  approvalDeadline: string | null
  reminderSentAt: string | null
  decidedAt: string | null
  decisionNote: string | null
  submittedAt: string | null
  submissionChannel: string | null
  submissionProof: string | null
  outcome: string | null
  createdAt: string
  offerTitle: string | null
  offerCompany: string | null
  offerUrl: string | null
  offerLocation: string | null
  contract: ContractKind
  cvVersion: number | null
  atsPassed: number | null
  atsApplicable: number | null
  fit: number | null
  priority: string | null
  submissionState: 'QUEUED' | 'NEEDS_USER' | 'FAILED' | 'DONE' | null
  submissionReport: { status?: string; reason?: string; filled?: string[]; confirmation?: string; screenshot?: string } | null
}

export type ApplicationEvent = { id: string; type: string; data: Record<string, unknown>; createdAt: string }

export type Dashboard = Record<
  | 'offers'
  | 'internships'
  | 'apprenticeships'
  | 'jobs'
  | 'permanent'
  | 'fixedTerm'
  | 'internshipsToValidate'
  | 'apprenticeshipsToValidate'
  | 'jobsToValidate'
  | 'relevant'
  | 'dossiers'
  | 'inProgress'
  | 'pendingApprovals'
  | 'approved'
  | 'submitted'
  | 'interviews'
  | 'responses'
  | 'aiQueue',
  number
>

export type AppNotification = {
  id: string
  type: string
  title: string
  body: string
  link: string | null
  createdAt: string
  readAt: string | null
}

export const STATUS_LABELS: Record<ApplicationStatus, string> = {
  PENDING_APPROVAL: 'À approuver',
  ON_HOLD: 'En attente',
  APPROVED: 'Approuvée, à envoyer',
  REJECTED: 'Refusée',
  CORRECTION_REQUESTED: 'Correction demandée',
  EXPIRED: 'Expirée ou remplacée',
  SUBMITTED: 'Envoyée',
  REPLIED: 'Réponse reçue',
  INTERVIEW: 'Entretien',
  CLOSED: 'Close',
}

@Injectable({ providedIn: 'root' })
export class ApplicationsApi {
  private readonly http = inject(HttpClient)
  private readonly base = '/api/v1/applications'

  list(): Promise<Application[]> {
    return firstValueFrom(this.http.get<Application[]>(this.base))
  }

  events(id: string): Promise<ApplicationEvent[]> {
    return firstValueFrom(this.http.get<ApplicationEvent[]>(`${this.base}/${id}/events`))
  }

  act(id: string, action: 'approve' | 'reject' | 'hold' | 'correction', note?: string): Promise<Application> {
    return firstValueFrom(this.http.post<Application>(`${this.base}/${id}/${action}`, { note: note ?? null }))
  }

  submitInChrome(id: string): Promise<Application> {
    return firstValueFrom(this.http.post<Application>(`${this.base}/${id}/submit`, null))
  }

  submitted(id: string, channel: string, proof: string): Promise<Application> {
    return firstValueFrom(this.http.post<Application>(`${this.base}/${id}/submitted`, { channel, proof }))
  }

  response(id: string, kind: 'REPLIED' | 'INTERVIEW' | 'CLOSED', note: string): Promise<Application> {
    return firstValueFrom(this.http.post<Application>(`${this.base}/${id}/response`, { kind, note }))
  }

  dashboard(): Promise<Dashboard> {
    return firstValueFrom(this.http.get<Dashboard>('/api/v1/dashboard'))
  }

  notifications(): Promise<AppNotification[]> {
    return firstValueFrom(this.http.get<AppNotification[]>('/api/v1/notifications'))
  }

  notificationSummary(): Promise<{ unread: number; email: boolean }> {
    return firstValueFrom(this.http.get<{ unread: number; email: boolean }>('/api/v1/notifications/summary'))
  }

  readAll(): Promise<void> {
    return firstValueFrom(this.http.post<void>('/api/v1/notifications/read-all', null))
  }
}
