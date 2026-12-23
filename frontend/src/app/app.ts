import { DatePipe } from '@angular/common'
import { Component, DestroyRef, ElementRef, afterRenderEffect, inject, signal, viewChild } from '@angular/core'
import { Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router'

import { ApplicationsApi, type AppNotification } from './core/applications-api'
import { offline } from './core/connection'

const POLL_MS = 30000

/** Cadre de l'appli : cinq entrées, le nombre de dossiers à valider, et les notifications dans un panneau. */
@Component({
  selector: 'app-root',
  imports: [DatePipe, RouterOutlet, RouterLink, RouterLinkActive],
  host: { '(document:click)': 'closeMenus($event)', '(document:keydown.escape)': 'close()' },
  template: `
    <header class="topbar">
      <a class="brand" routerLink="/tableau-de-bord">ACIP</a>
      <nav class="mainnav" aria-label="Navigation principale">
        <a routerLink="/tableau-de-bord" routerLinkActive="current">Accueil</a>
        <a routerLink="/offres" routerLinkActive="current">Offres</a>
        <a routerLink="/candidatures" routerLinkActive="current">Candidatures @if (toValidate()) { <span class="count" [attr.aria-label]="toValidate() + ' à valider'">{{ toValidate() }}</span> }</a>
        <a routerLink="/profil" routerLinkActive="current">Profil</a>
        <a routerLink="/reglages" routerLinkActive="current">Réglages</a>
      </nav>
      <button type="button" class="icon-btn" aria-haspopup="dialog" [attr.aria-label]="unread() ? 'Notifications, ' + unread() + ' non lues' : 'Notifications'" (click)="open()">
        <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M6 9a6 6 0 0 1 12 0c0 6 2.5 7 2.5 7h-17S6 15 6 9" /><path d="M10 20a2.2 2.2 0 0 0 4 0" />
        </svg>
        @if (unread()) { <span class="dot"></span> }
      </button>
    </header>
    <main class="container">
      @if (offline()) { <div class="notice error" role="alert" style="margin-bottom: 20px"><span><b>ACIP ne répond pas.</b> Vérifie que Docker Desktop fonctionne, puis recharge la page.</span></div> }
      <router-outlet />
    </main>
    @if (notifications(); as list) {
      <button type="button" class="backdrop" tabindex="-1" aria-label="Fermer les notifications" (click)="close()"></button>
      <aside class="drawer" role="dialog" aria-modal="true" aria-label="Notifications">
        <div class="page-head">
          <h2>Notifications</h2>
          <button #closer type="button" class="link" (click)="close()">Fermer</button>
        </div>
        @for (n of list; track n.id) {
          <div class="notif" [class.unread]="!n.readAt">
            <b>{{ n.title }}</b>
            <p class="small">{{ n.body }}</p>
            <div class="actions small">
              <span class="muted">{{ n.createdAt | date: 'd MMM, HH:mm' }}</span>
              @if (n.link) { <button type="button" class="link" (click)="follow(n.link)">Ouvrir</button> }
            </div>
          </div>
        } @empty { <p class="empty">Aucune notification.</p> }
      </aside>
    }
  `,
})
export class App {
  private readonly api = inject(ApplicationsApi)
  private readonly router = inject(Router)
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef)
  private readonly closer = viewChild<ElementRef<HTMLButtonElement>>('closer')
  protected readonly offline = offline
  protected readonly unread = signal(0)
  protected readonly toValidate = signal(0)
  /** null : panneau fermé. */
  protected readonly notifications = signal<AppNotification[] | null>(null)

  constructor() {
    const refresh = () => {
      this.api.notificationSummary().then((s) => this.unread.set(s.unread)).catch(() => undefined)
      this.api.dashboard().then((d) => this.toValidate.set(d.pendingApprovals)).catch(() => undefined)
    }
    refresh()
    const timer = setInterval(refresh, POLL_MS)
    inject(DestroyRef).onDestroy(() => clearInterval(timer))
    afterRenderEffect(() => this.closer()?.nativeElement.focus())
  }

  /** Ouvrir le panneau vaut lecture : les points « non lu » restent visibles jusqu'à sa fermeture. */
  protected async open(): Promise<void> {
    this.notifications.set(await this.api.notifications().catch(() => []))
    await this.api.readAll().catch(() => undefined)
    this.unread.set(0)
  }

  protected close(): void {
    this.closeMenus()
    if (!this.notifications()) return
    this.notifications.set(null)
    this.host.nativeElement.querySelector<HTMLElement>('.icon-btn')?.focus()
  }

  protected follow(link: string): void {
    this.close()
    void this.router.navigateByUrl(link)
  }

  /** Un clic hors d'un menu « Plus », ou sur l'une de ses actions, le referme. */
  protected closeMenus(event?: Event): void {
    const target = event?.target as Element | undefined
    for (const menu of this.host.nativeElement.querySelectorAll<HTMLDetailsElement>('details.menu[open]')) {
      if (!target || !menu.contains(target) || target.closest('.menu > div button')) menu.open = false
    }
  }
}
