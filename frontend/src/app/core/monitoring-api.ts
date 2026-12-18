import { HttpClient } from '@angular/common/http'
import { Injectable, inject } from '@angular/core'
import { firstValueFrom } from 'rxjs'

export type Row = Record<string, string | number | null>
export type Monitoring = {
  counts: { waiting: number; suspended: number; running: number; done24h: number; dead: number }
  lastWorkerActivity: string | null
  active: Row[]
  dead: Row[]
  runs: Row[]
  byType: Row[]
}

@Injectable({ providedIn: 'root' })
export class MonitoringApi {
  private readonly http = inject(HttpClient)

  overview(): Promise<Monitoring> {
    return firstValueFrom(this.http.get<Monitoring>('/api/v1/monitoring'))
  }

  retry(id: string): Promise<void> {
    return firstValueFrom(this.http.post<void>(`/api/v1/monitoring/tasks/${id}/retry`, null))
  }
}
