import { DatePipe } from '@angular/common'
import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core'

import { MonitoringApi, type Monitoring, type Row } from '../core/monitoring-api'
import { errorMessage } from '../core/profile-api'

const TASK_LABELS: Record<string, string> = {
  'offer.fetch': "Lecture d'une annonce",
  'offer.analyze': "Analyse d'une offre",
  'match.compute': 'Comparaison avec ton profil',
  'cv.generate': "Rédaction d'un CV et d'une lettre",
  'ats.evaluate': "Tests d'un CV",
  'cv.optimize': "Amélioration d'un CV",
  'application.submit': "Envoi d'une candidature",
  'profile.extract': 'Lecture de ton document',
}

/** Activité : ce qu'ACIP fait en ce moment et ce qui a échoué ; le reste est replié. */
@Component({
  selector: 'app-agents-page',
  imports: [DatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (message(); as m) { <div class="notice toast" [class.error]="m.kind === 'error'" role="status"><span class="grow">{{ m.text }}</span><button type="button" class="link" (click)="message.set(null)">Fermer</button></div> }
    @if (data(); as d) {
      <div class="stack">
        <p style="margin: 0">{{ d.counts.running + d.counts.waiting + d.counts.suspended ? d.counts.running + ' tâche(s) en cours, ' + (d.counts.waiting + d.counts.suspended) + ' en attente.' : 'ACIP a tout terminé.' }}
          <span class="muted">Dernière activité : {{ d.lastWorkerActivity ? (d.lastWorkerActivity | date: "d MMM 'à' HH:mm") : 'aucune' }}.</span></p>
        @if (failures().length) {
          <section class="card"><h2>À relancer</h2>
            <ul class="rows">@for (t of failures(); track t['id']) {
              <li class="row-flex" style="padding: 10px 0"><div class="grow"><span class="row-title">{{ label(t) }}</span><span class="row-sub">{{ t['last_error'] }}</span></div>
                <button type="button" (click)="retry(t)">Relancer</button></li> }</ul>
          </section>
        }
        @if (d.active.length) {
          <section class="card"><h2>En ce moment</h2>
            <ul class="rows">@for (g of groups(); track g.label) {
              <li class="row-flex" style="padding: 10px 0"><span class="grow">{{ g.label }}</span>
                @if (g.running) { <span class="pill info">{{ g.running }} en cours</span> }
                @if (g.waiting) { <span class="pill">{{ g.waiting }} en attente</span> }</li> }</ul>
          </section>
        }
        <details class="card"><summary class="row-title" style="cursor: pointer">Détails techniques</summary>
          <h3>Durées sur 7 jours</h3>
          <div class="table-wrap"><table class="grid-table">
            <thead><tr><th>Tâche</th><th>Exécutions</th><th>Échecs</th><th>Durée moyenne</th><th>Jetons</th></tr></thead>
            <tbody>@for (t of d.byType; track t['type']) { <tr><td>{{ label(t) }}</td><td>{{ t['runs'] }}</td><td>{{ t['failed'] }}</td><td>{{ seconds(t['avg_ms']) }}</td><td>{{ t['tokens'] }}</td></tr> }</tbody></table></div>
          <h3>Dernières exécutions</h3>
          <div class="table-wrap"><table class="grid-table">
            <thead><tr><th>Fin</th><th>Tâche</th><th>Statut</th><th>Modèle</th><th>Durée</th><th>Erreur</th></tr></thead>
            <tbody>@for (r of d.runs; track r['id']) { <tr><td>{{ r['finished_at'] | date: 'd MMM, HH:mm' }}</td><td>{{ label(r) }}</td><td>{{ r['status'] }}</td><td>{{ r['model'] }}</td><td>{{ seconds(r['duration_ms']) }}</td><td class="small">{{ r['error'] }}</td></tr> }</tbody></table></div>
        </details>
      </div>
    }
  `,
})
export class AgentsPage {
  private readonly api = inject(MonitoringApi)
  protected readonly data = signal<Monitoring | null>(null)
  /** Une tâche annulée parce qu'une version plus récente la remplace n'est pas un échec. */
  protected readonly failures = computed(() => this.data()?.dead.filter((t) => !/^Annul[ée]e/.test(String(t['last_error'] ?? ''))) ?? [])
  /** Une ligne par type de tâche, celles en cours d'abord : la file peut en compter des dizaines. */
  protected readonly groups = computed(() => {
    const groups = new Map<string, { label: string; running: number; waiting: number }>()
    for (const t of this.data()?.active ?? []) {
      const label = this.label(t)
      const group = groups.get(label) ?? { label, running: 0, waiting: 0 }
      if (t['status'] === 'LEASED') group.running++
      else group.waiting++
      groups.set(label, group)
    }
    return [...groups.values()].sort((a, b) => b.running - a.running || b.waiting - a.waiting)
  })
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

  protected label(t: Row): string {
    return TASK_LABELS[String(t['type'])] ?? String(t['type'])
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
