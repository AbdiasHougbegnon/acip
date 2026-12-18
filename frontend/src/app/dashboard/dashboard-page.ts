import { DatePipe } from '@angular/common'
import { ChangeDetectionStrategy, Component, DestroyRef, inject, signal } from '@angular/core'
import { RouterLink } from '@angular/router'

import { ApplicationsApi, type AppNotification, type Dashboard } from '../core/applications-api'
import { errorMessage } from '../core/profile-api'

const POLL_MS = 15000

/** Tableau de bord : compteurs réels et dernières notifications, actualisés toutes les 15 s. */
@Component({
  selector: 'app-dashboard-page',
  imports: [DatePipe, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Tableau de bord</h1>
    @if (error(); as e) { <div class="notice error">{{ e }}</div> }
    @if (counts(); as c) {
      <section class="card">
        <div class="tiles">
          @for (t of tiles; track t.key) {
            <a class="tile" [routerLink]="t.link"><b>{{ c[t.key] }}</b><span>{{ t.label }}</span></a>
          }
        </div>
        <p class="small muted">Compteurs lus directement dans la base. File IA : {{ c.aiQueue }} tâche(s) en attente ou en cours.</p>
      </section>
    }
    <section class="card">
      <h2>Notifications @if (notifications().length) { <button type="button" class="link" (click)="readAll()">Tout marquer comme lu</button> }</h2>
      @if (!emailEnabled()) { <p class="small muted">E-mail non configuré : les notifications restent dans l'appli (voir le README, section SMTP).</p> }
      @for (n of notifications(); track n.id) {
        <div class="notif" [class.unread]="!n.readAt">
          <b>{{ n.title }}</b> <span class="small muted">{{ n.createdAt | date: 'short' }}</span>
          <div class="small">{{ n.body }}</div>
          @if (n.link) { <a class="small" [routerLink]="n.link.split('?')[0]">Ouvrir</a> }
        </div>
      } @empty {
        <p class="muted">Aucune notification.</p>
      }
    </section>
  `,
})
export class DashboardPage {
  private readonly api = inject(ApplicationsApi)
  protected readonly counts = signal<Dashboard | null>(null)
  protected readonly notifications = signal<AppNotification[]>([])
  protected readonly emailEnabled = signal(true)
  protected readonly error = signal<string | null>(null)
  protected readonly tiles: { key: keyof Dashboard; label: string; link: string }[] = [
    { key: 'offers', label: 'offres détectées', link: '/offres' },
    { key: 'internships', label: 'stages', link: '/offres' },
    { key: 'apprenticeships', label: 'alternances', link: '/offres' },
    { key: 'jobs', label: 'emplois', link: '/offres' },
    { key: 'relevant', label: 'offres pertinentes', link: '/offres' },
    { key: 'dossiers', label: 'dossiers générés', link: '/offres' },
    { key: 'pendingApprovals', label: 'validations en attente', link: '/candidatures' },
    { key: 'submitted', label: 'candidatures envoyées', link: '/candidatures' },
    { key: 'responses', label: 'réponses reçues', link: '/candidatures' },
    { key: 'interviews', label: 'entretiens', link: '/candidatures' },
  ]

  constructor() {
    void this.load()
    const timer = setInterval(() => void this.load(), POLL_MS)
    inject(DestroyRef).onDestroy(() => clearInterval(timer))
  }

  private async load(): Promise<void> {
    try {
      const [counts, notifications, summary] = await Promise.all([
        this.api.dashboard(),
        this.api.notifications(),
        this.api.notificationSummary(),
      ])
      this.counts.set(counts)
      this.notifications.set(notifications)
      this.emailEnabled.set(summary.email)
      this.error.set(null)
    } catch (error) {
      this.error.set(errorMessage(error))
    }
  }

  protected async readAll(): Promise<void> {
    await this.api.readAll()
    await this.load()
  }
}
