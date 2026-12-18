import { HttpClient } from '@angular/common/http'
import { Injectable, inject } from '@angular/core'
import { firstValueFrom } from 'rxjs'

export type DiscoverySource = {
  id: string
  kind: 'LBA' | 'EMAIL_ALERTS'
  name: string
  enabled: boolean
  config: Record<string, unknown>
  lastRunAt: string | null
  lastStatus: string | null
  lastError: string | null
  configured: boolean
}

export type DiscoveryRun = {
  id: string
  sourceId: string
  startedAt: string
  finishedAt: string | null
  status: string
  found: number
  created: number
  message: string | null
}

export type Company = {
  id: string
  name: string
  website: string | null
  careers_url: string | null
  ats_kind: 'GREENHOUSE' | 'LEVER' | 'SMARTRECRUITERS' | null
  ats_id: string | null
  cac40: boolean
  enabled: boolean
  last_run_at: string | null
  last_status: string | null
  last_error: string | null
}

export type CompanyInput = {
  name?: string
  website?: string | null
  careersUrl?: string | null
  atsKind?: string | null
  atsId?: string | null
  enabled?: boolean
}

@Injectable({ providedIn: 'root' })
export class DiscoveryApi {
  private readonly http = inject(HttpClient)
  private readonly base = '/api/v1/discovery'

  sources(): Promise<DiscoverySource[]> {
    return firstValueFrom(this.http.get<DiscoverySource[]>(`${this.base}/sources`))
  }

  runs(): Promise<DiscoveryRun[]> {
    return firstValueFrom(this.http.get<DiscoveryRun[]>(`${this.base}/runs`))
  }

  update(id: string, enabled: boolean, config: Record<string, unknown>): Promise<void> {
    return firstValueFrom(this.http.put<void>(`${this.base}/sources/${id}`, { enabled, config }))
  }

  companies(): Promise<Company[]> {
    return firstValueFrom(this.http.get<Company[]>('/api/v1/companies'))
  }

  saveCompany(id: string | null, input: CompanyInput): Promise<void> {
    return firstValueFrom(
      id ? this.http.put<void>(`/api/v1/companies/${id}`, input) : this.http.post<void>('/api/v1/companies', input),
    )
  }

  deleteCompany(id: string): Promise<void> {
    return firstValueFrom(this.http.delete<void>(`/api/v1/companies/${id}`))
  }

  runNow(): Promise<DiscoveryRun[]> {
    return firstValueFrom(this.http.post<DiscoveryRun[]>(`${this.base}/run`, null))
  }
}
