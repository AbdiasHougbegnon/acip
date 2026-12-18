import { DatePipe, JsonPipe } from '@angular/common'
import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core'

import { DiscoveryApi, type Company, type DiscoveryRun, type DiscoverySource } from '../core/discovery-api'
import { errorMessage } from '../core/profile-api'

/** Sources de collecte : activation, réglages (JSON), dernier passage, historique et collecte immédiate. */
@Component({
  selector: 'app-sources-page',
  imports: [DatePipe, JsonPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Sources d'offres</h1>
    @if (message(); as m) { <div class="notice" [class.error]="m.kind === 'error'">{{ m.text }}</div> }
    <section class="card">
      <p class="small muted">La collecte tourne toutes les deux heures quand le portable est allumé et connecté ; les alertes e-mail sont lues toutes les deux minutes. Les clés et mots de passe se règlent dans <code>.env</code>, jamais ici.</p>
      <button type="button" class="primary" [disabled]="busy()" (click)="runNow()">Lancer une collecte maintenant</button>
    </section>
    @for (s of sources(); track s.id) {
      <section class="card">
        <h2>{{ s.name }}
          @if (!s.configured) { <span class="badge">non configurée</span> }
        </h2>
        <label class="field check"><input type="checkbox" [checked]="s.enabled" (change)="toggle(s, $any($event.target).checked)" /> Active</label>
        <p class="small">Dernier passage : {{ s.lastRunAt ? (s.lastRunAt | date: 'medium') : 'jamais' }} {{ s.lastStatus ?? '' }}
          @if (s.lastError) { <br /><span class="muted">{{ s.lastError }}</span> }</p>
        <label class="field">Réglages
          <textarea rows="5" [value]="s.config | json" (change)="edit(s, $any($event.target).value)"></textarea>
        </label>
      </section>
    }
    <section class="card">
      <h2>Entreprises suivies <span class="count">{{ companies().length }}</span></h2>
      <p class="small muted">Les sites carrières sont lus quand l'entreprise publie ses offres via une API publique : Greenhouse (identifiant du « board »), Lever (identifiant du site) ou SmartRecruiters (identifiant de l'entreprise). Les autres restent couvertes par La bonne alternance et les alertes e-mail. Composition du CAC 40 à vérifier sur le site d'Euronext.</p>
      <div class="row-actions">
        <label class="field">Ajouter une entreprise<input type="text" [value]="newCompany()" (input)="newCompany.set($any($event.target).value)" /></label>
        <button type="button" [disabled]="!newCompany().trim()" (click)="addCompany()">Ajouter</button>
      </div>
      <table class="grid-table">
        <thead><tr><th>Suivie</th><th>Entreprise</th><th>Site carrières</th><th>ATS</th><th>Identifiant</th><th>Dernière lecture</th><th></th></tr></thead>
        <tbody>
          @for (c of companies(); track c.id) {
            <tr>
              <td><input type="checkbox" [checked]="c.enabled" [attr.aria-label]="'Suivre ' + c.name" (change)="saveCompany(c, { enabled: $any($event.target).checked })" /></td>
              <td>{{ c.name }}@if (c.cac40) { <span class="small muted"> CAC 40</span> }</td>
              <td><input type="url" [value]="c.careers_url ?? ''" [attr.aria-label]="'Site carrières de ' + c.name" (change)="saveCompany(c, { careersUrl: $any($event.target).value })" /></td>
              <td><select [value]="c.ats_kind ?? ''" [attr.aria-label]="'ATS de ' + c.name" (change)="kinds[c.id] = $any($event.target).value; saveAts(c)">
                <option value="">—</option><option value="GREENHOUSE">Greenhouse</option><option value="LEVER">Lever</option><option value="SMARTRECRUITERS">SmartRecruiters</option>
              </select></td>
              <td><input type="text" [value]="c.ats_id ?? ''" [attr.aria-label]="'Identifiant ATS de ' + c.name" (change)="ids[c.id] = $any($event.target).value; saveAts(c)" /></td>
              <td class="small">{{ c.last_run_at ? (c.last_run_at | date: 'short') : '' }} {{ c.last_status ?? '' }} @if (c.last_error) { <span class="muted">{{ c.last_error }}</span> }</td>
              <td>@if (!c.cac40) { <button type="button" class="link" (click)="deleteCompany(c)">Retirer</button> }</td>
            </tr>
          }
        </tbody>
      </table>
    </section>
    <section class="card">
      <h2>Historique</h2>
      <table class="grid-table">
        <thead><tr><th>Début</th><th>Source</th><th>Statut</th><th>Trouvées</th><th>Nouvelles</th><th>Message</th></tr></thead>
        <tbody>
          @for (r of runs(); track r.id) {
            <tr><td>{{ r.startedAt | date: 'short' }}</td><td>{{ name(r.sourceId) }}</td><td>{{ r.status }}</td><td>{{ r.found }}</td><td>{{ r.created }}</td><td class="small">{{ r.message }}</td></tr>
          } @empty { <tr><td colspan="6" class="muted">Aucun passage pour l'instant.</td></tr> }
        </tbody>
      </table>
    </section>
  `,
})
export class SourcesPage {
  private readonly api = inject(DiscoveryApi)
  protected readonly sources = signal<DiscoverySource[]>([])
  protected readonly runs = signal<DiscoveryRun[]>([])
  protected readonly busy = signal(false)
  protected readonly companies = signal<Company[]>([])
  protected readonly newCompany = signal('')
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
      this.message.set({ kind: 'info', text: runs.length ? `Collecte terminée : ${runs.map((r) => `${r.status}, ${r.created} nouvelle(s)`).join(' ; ')}` : 'Une collecte est déjà en cours.' })
      await this.load()
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    } finally {
      this.busy.set(false)
    }
  }
}
