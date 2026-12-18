import { DatePipe } from '@angular/common'
import { ChangeDetectionStrategy, Component, DestroyRef, inject, signal } from '@angular/core'

import { MonitoringApi, type Monitoring, type Row } from '../core/monitoring-api'
import { errorMessage } from '../core/profile-api'

/** Monitoring des agents : file des tâches, exécutions récentes, file des échecs avec relance. */
@Component({
  selector: 'app-agents-page',
  imports: [DatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Agents</h1>
    @if (message(); as m) { <div class="notice" [class.error]="m.kind === 'error'">{{ m.text }}</div> }
    @if (data(); as d) {
      <section class="card">
        <div class="tiles">
          <div class="tile"><b>{{ d.counts.waiting }}</b><span>en attente</span></div>
          <div class="tile"><b>{{ d.counts.suspended }}</b><span>suspendues (réessai différé)</span></div>
          <div class="tile"><b>{{ d.counts.running }}</b><span>en cours</span></div>
          <div class="tile"><b>{{ d.counts.done24h }}</b><span>terminées (24 h)</span></div>
          <div class="tile"><b>{{ d.counts.dead }}</b><span>en erreur</span></div>
        </div>
        <p class="small muted">Dernière activité du worker : {{ d.lastWorkerActivity ? (d.lastWorkerActivity | date: 'medium') : 'aucune' }}. Le worker tourne seulement quand le portable est allumé.</p>
      </section>
      @if (d.dead.length) {
        <section class="card">
          <h2>File des échecs</h2>
          <table class="grid-table">
            <thead><tr><th>Type</th><th>Tentatives</th><th>Dernière erreur</th><th></th></tr></thead>
            <tbody>
              @for (t of d.dead; track t['id']) {
                <tr><td>{{ t['type'] }}</td><td>{{ t['attempts'] }}</td><td class="small">{{ t['last_error'] }}</td>
                  <td><button type="button" (click)="retry(t)">Relancer</button></td></tr>
              }
            </tbody>
          </table>
        </section>
      }
      <section class="card">
        <h2>En attente et en cours</h2>
        <table class="grid-table">
          <thead><tr><th>Type</th><th>Statut</th><th>Tentatives</th><th>Disponible à</th><th>Info</th></tr></thead>
          <tbody>
            @for (t of d.active; track t['id']) {
              <tr><td>{{ t['type'] }}</td><td>{{ t['status'] }}</td><td>{{ t['attempts'] }}/{{ t['max_attempts'] }}</td>
                <td>{{ t['available_at'] | date: 'short' }}</td><td class="small">{{ t['last_error'] }}</td></tr>
            } @empty { <tr><td colspan="5" class="muted">File vide.</td></tr> }
          </tbody>
        </table>
      </section>
      <section class="card">
        <h2>Par agent (7 jours)</h2>
        <table class="grid-table">
          <thead><tr><th>Type</th><th>Exécutions</th><th>Échecs</th><th>Durée moyenne</th><th>Jetons</th></tr></thead>
          <tbody>
            @for (t of d.byType; track t['type']) {
              <tr><td>{{ t['type'] }}</td><td>{{ t['runs'] }}</td><td>{{ t['failed'] }}</td><td>{{ seconds(t['avg_ms']) }}</td><td>{{ t['tokens'] }}</td></tr>
            }
          </tbody>
        </table>
      </section>
      <section class="card">
        <h2>Dernières exécutions</h2>
        <table class="grid-table">
          <thead><tr><th>Fin</th><th>Type</th><th>Statut</th><th>Modèle</th><th>Consigne</th><th>Durée</th><th>Jetons</th><th>Erreur</th></tr></thead>
          <tbody>
            @for (r of d.runs; track r['id']) {
              <tr><td>{{ r['finished_at'] | date: 'short' }}</td><td>{{ r['type'] }}</td><td>{{ r['status'] }}</td><td>{{ r['model'] }}</td>
                <td>{{ r['prompt_version'] }}</td><td>{{ seconds(r['duration_ms']) }}</td>
                <td>{{ (+(r['prompt_tokens'] ?? 0)) + (+(r['output_tokens'] ?? 0)) }}</td><td class="small">{{ r['error'] }}</td></tr>
            }
          </tbody>
        </table>
      </section>
    }
  `,
})
export class AgentsPage {
  private readonly api = inject(MonitoringApi)
  protected readonly data = signal<Monitoring | null>(null)
  protected readonly message = signal<{ kind: 'info' | 'error'; text: string } | null>(null)

  constructor() {
    void this.load()
    const timer = setInterval(() => void this.load(), 10000)
    inject(DestroyRef).onDestroy(() => clearInterval(timer))
  }

  private async load(): Promise<void> {
    try {
      this.data.set(await this.api.overview())
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected seconds(ms: string | number | null): string {
    return ms === null || ms === undefined ? '' : `${Math.round(Number(ms) / 1000)} s`
  }

  protected async retry(t: Row): Promise<void> {
    try {
      await this.api.retry(String(t['id']))
      this.message.set({ kind: 'info', text: 'Tâche relancée.' })
      await this.load()
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }
}
