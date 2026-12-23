import { HttpClient } from '@angular/common/http'
import { Injectable, inject } from '@angular/core'
import { firstValueFrom } from 'rxjs'

import type { ContractKind } from './contracts'

export type AutoRule = {
  id: string
  name: string
  isDefault: boolean
  enabled: boolean
  startsOn: string | null
  endsOn: string | null
  contracts: ContractKind[]
  cac40: boolean
  allCompanies: boolean
  companies: string[]
}

export type AutoRules = { rules: AutoRule[]; active: string[]; matching: number; remaining: number }

@Injectable({ providedIn: 'root' })
export class AutoRulesApi {
  private readonly http = inject(HttpClient)
  private readonly base = '/api/v1/auto-rules'

  overview(): Promise<AutoRules> {
    return firstValueFrom(this.http.get<AutoRules>(this.base))
  }

  add(rule: Omit<AutoRule, 'id'>): Promise<AutoRule> {
    return firstValueFrom(this.http.post<AutoRule>(this.base, rule))
  }

  save(rule: AutoRule): Promise<AutoRule> {
    return firstValueFrom(this.http.put<AutoRule>(`${this.base}/${rule.id}`, rule))
  }

  delete(id: string): Promise<void> {
    return firstValueFrom(this.http.delete<void>(`${this.base}/${id}`))
  }
}
