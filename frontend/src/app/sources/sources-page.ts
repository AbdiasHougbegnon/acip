import { DatePipe, JsonPipe } from '@angular/common'
import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core'

import { DiscoveryApi, type Company, type DiscoveryRun, type DiscoverySource } from '../core/discovery-api'
import { errorMessage } from '../core/profile-api'

/** Sources de collecte : activation, réglages (JSON), dernier passage, historique et collecte immédiate. */
@Component({
  selector: 'app-sources-page',
  imports: [DatePipe, JsonPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (message(); as m) { <div class="notice toast" [class.error]="m.kind === 'error'" role="status"><span class="grow">{{ m.text }}</span><button type="button" class="link" (click)="message.set(null)">Fermer</button></div> }
    <div class="stack">
      <div class="row-flex wrap">
        <p class="muted grow" style="margin: 0">ACIP cherche de nouvelles offres toutes les deux heures, et lit tes alertes e-mail en continu.</p>
        <button type="button" class="primary" [disabled]="busy()" (click)="runNow()">{{ busy() ? 'Recherche…' : 'Chercher maintenant' }}</button>
      </div>
      <section class="card">
        <ul class="rows">
          @for (s of sources(); track s.id) {
            <li style="padding: 12px 0">
              <div class="row-flex">
                <div class="grow"><span class="row-title">{{ s.name }}</span>
                  <span class="row-sub">@if (!s.configured) { À configurer dans le fichier .env } @else if (s.lastStatus === 'FAILED') { Dernier passage en échec } @else { {{ s.lastRunAt ? 'Dernier passage le ' + (s.lastRunAt | date: 'd MMM à HH:mm') : 'Jamais lancée' }} }</span></div>
                <label class="field check"><input type="checkbox" [checked]="s.enabled" [attr.aria-label]="'Activer ' + s.name" (change)="toggle(s, $any($event.target).checked)" /> Active</label>
              </div>
              @if (s.lastError) { <p class="small muted" style="margin: 6px 0 0">{{ s.lastError }}</p> }
              <details class="small"><summary class="muted" style="cursor: pointer; padding: 6px 0">Réglages avancés</summary>
                <textarea class="code" rows="6" [attr.aria-label]="'Réglages de ' + s.name" [value]="s.config | json" (change)="edit(s, $any($event.target).value)"></textarea></details>
            </li>
          }
        </ul>
      </section>
      <section class="card">
        <h2>Entreprises suivies</h2>
        <div class="row-flex wrap" style="margin-bottom: 8px">
          <input type="search" class="grow" aria-label="Chercher ou ajouter une entreprise" placeholder="Chercher ou ajouter une entreprise" [value]="newCompany()" (input)="newCompany.set($any($event.target).value)" />
          <button type="button" [disabled]="!newCompany().trim() || shownCompanies().length > 0" (click)="addCompany()">Ajouter</button>
        </div>
        <ul class="rows" style="max-height: 440px; overflow-y: auto">
          @for (c of shownCompanies(); track c.id) {
            <li>
              <div class="row-flex" style="padding: 8px 4px">
                <label class="field check grow"><input type="checkbox" [checked]="c.enabled" [attr.aria-label]="'Suivre ' + c.name" (change)="saveCompany(c, { enabled: $any($event.target).checked })" /> {{ c.name }}</label>
                @if (c.ats_kind) { <span class="pill ok">site lu</span> }
                <button type="button" class="link small" [attr.aria-expanded]="editing() === c.id" (click)="editing.set(editing() === c.id ? null : c.id)">{{ editing() === c.id ? 'Fermer' : 'Modifier' }}</button>
              </div>
              @if (editing() === c.id) {
                <div class="field-grid" style="padding: 4px 4px 16px">
                  <label class="field wide">Site carrières<input type="url" [value]="c.careers_url ?? ''" (change)="saveCompany(c, { careersUrl: $any($event.target).value })" /></label>
                  <label class="field">Outil de recrutement<select [value]="c.ats_kind ?? ''" (change)="kinds[c.id] = $any($event.target).value; saveAts(c)">
                    <option value="">Inconnu</option><option value="GREENHOUSE">Greenhouse</option><option value="LEVER">Lever</option><option value="SMARTRECRUITERS">SmartRecruiters</option>
                  </select></label>
                  <label class="field">Identifiant<input type="text" [value]="c.ats_id ?? ''" (change)="ids[c.id] = $any($event.target).value; saveAts(c)" /></label>
                  @if (c.last_error) { <p class="small muted wide">{{ c.last_error }}</p> }
                  @if (!c.cac40) { <button type="button" class="link danger" style="text-align: left" (click)="deleteCompany(c)">Ne plus suivre</button> }
                </div>
              }
            </li>
          } @empty { <li class="empty">Aucune entreprise à ce nom. Tu peux l'ajouter.</li> }
        </ul>
      </section>
      <details class="card"><summary class="row-title" style="cursor: pointer">Historique des recherches</summary>
        <div class="table-wrap" style="margin-top: 12px"><table class="grid-table">
          <thead><tr><th>Date</th><th>Source</th><th>Trouvées</th><th>Nouvelles</th><th>Message</th></tr></thead>
          <tbody>
            @for (r of runs(); track r.id) { <tr><td>{{ r.startedAt | date: 'd MMM, HH:mm' }}</td><td>{{ name(r.sourceId) }}</td><td>{{ r.found }}</td><td>{{ r.created }}</td><td class="small">{{ r.message }}</td></tr> }
            @empty { <tr><td colspan="5" class="muted">Aucun passage pour l'instant.</td></tr> }
          </tbody></table></div>
      </details>
    </div>
  `,
})
export class SourcesPage {
  private readonly api = inject(DiscoveryApi)
  protected readonly sources = signal<DiscoverySource[]>([])
  protected readonly runs = signal<DiscoveryRun[]>([])
  protected readonly busy = signal(false)
  protected readonly companies = signal<Company[]>([])
  /** Sert à chercher ; sans résultat, le même texte s'ajoute à la liste. */
  protected readonly newCompany = signal('')
  protected readonly editing = signal<string | null>(null)
  protected readonly shownCompanies = computed(() => {
    const wanted = this.newCompany().trim().toLowerCase()
    return this.companies().filter((c) => c.name.toLowerCase().includes(wanted))
  })
  protected readonly kinds: Record<string, string> = {}
  protected readonly ids: Record<string, string> = {}
  protected readonly message = signal<{ kind: 'info' | 'error'; text: string } | null>(null)

  constructor() {
    void this.load()
  }

  private async load(): Promise<void> {
    try {
      const [sources, runs, companies] = await Promise.all([this.api.sources(), this.api.runs(), this.api.companies()])
      this.sources.set(sources)
      this.runs.set(runs)
      this.companies.set(companies)
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected name(id: string): string {
    return this.sources().find((s) => s.id === id)?.name ?? id
  }

  protected async toggle(s: DiscoverySource, enabled: boolean): Promise<void> {
    await this.save(s, enabled, s.config)
  }

  protected async edit(s: DiscoverySource, text: string): Promise<void> {
    try {
      await this.save(s, s.enabled, JSON.parse(text) as Record<string, unknown>)
    } catch {
      this.message.set({ kind: 'error', text: 'Réglages refusés : le texte doit être un objet JSON valide.' })
    }
  }

  private async save(s: DiscoverySource, enabled: boolean, config: Record<string, unknown>): Promise<void> {
    try {
      await this.api.update(s.id, enabled, config)
      this.message.set({ kind: 'info', text: 'Source enregistrée.' })
      await this.load()
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected async saveCompany(c: Company, change: { enabled?: boolean; careersUrl?: string }): Promise<void> {
    await this.persist(c.id, {
      website: c.website,
      careersUrl: change.careersUrl ?? c.careers_url,
      atsKind: c.ats_kind,
      atsId: c.ats_id,
      enabled: change.enabled ?? c.enabled,
    })
  }

  /** Le type et l'identifiant vont ensemble : enregistrés quand les deux sont renseignés, ou vidés ensemble. */
  protected async saveAts(c: Company): Promise<void> {
    const kind = this.kinds[c.id] ?? c.ats_kind ?? ''
    const id = this.ids[c.id] ?? c.ats_id ?? ''
    if (!!kind !== !!id.trim()) return
    await this.persist(c.id, { website: c.website, careersUrl: c.careers_url, atsKind: kind || null, atsId: id.trim() || null, enabled: c.enabled })
  }

  protected async addCompany(): Promise<void> {
    await this.persist(null, { name: this.newCompany().trim() })
    this.newCompany.set('')
  }

  protected async deleteCompany(c: Company): Promise<void> {
    if (!confirm(`Ne plus suivre ${c.name} ?`)) return
    try {
      await this.api.deleteCompany(c.id)
      await this.load()
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  private async persist(id: string | null, input: Parameters<DiscoveryApi['saveCompany']>[1]): Promise<void> {
    try {
      await this.api.saveCompany(id, input)
      this.message.set({ kind: 'info', text: 'Entreprise enregistrée.' })
      await this.load()
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected async runNow(): Promise<void> {
    this.busy.set(true)
    try {
      const runs = await this.api.runNow()
      this.message.set({ kind: 'info', text: runs.length ? `Recherche terminée : ${runs.reduce((n, r) => n + r.created, 0)} nouvelle(s) offre(s).` : 'Une recherche est déjà en cours.' })
      await this.load()
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    } finally {
      this.busy.set(false)
    }
  }
}
