import { DatePipe, JsonPipe } from '@angular/common'
import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core'

import { DiscoveryApi, type DiscoveryRun, type DiscoverySource } from '../core/discovery-api'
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
  protected readonly message = signal<{ kind: 'info' | 'error'; text: string } | null>(null)

  constructor() {
    void this.load()
  }

  private async load(): Promise<void> {
    try {
      const [sources, runs] = await Promise.all([this.api.sources(), this.api.runs()])
      this.sources.set(sources)
      this.runs.set(runs)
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
