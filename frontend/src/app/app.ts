import { Component, DestroyRef, inject, signal } from '@angular/core'
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router'

import { ApplicationsApi } from './core/applications-api'

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  template: `
    <nav class="topbar">
      <span class="brand">ACIP</span>
      <a routerLink="/tableau-de-bord" routerLinkActive="current">Tableau de bord</a>
      <a routerLink="/profil" routerLinkActive="current">Profil</a>
      <a routerLink="/offres" routerLinkActive="current">Offres</a>
      <a routerLink="/candidatures" routerLinkActive="current">Candidatures</a>
      <a routerLink="/sources" routerLinkActive="current">Sources</a>
      <a routerLink="/agents" routerLinkActive="current">Agents</a>
      @if (unread()) { <a routerLink="/tableau-de-bord" class="bell" [attr.aria-label]="unread() + ' notification(s) non lue(s)'">🔔 {{ unread() }}</a> }
    </nav>
    <div class="container"><router-outlet /></div>
  `,
})
export class App {
  private readonly api = inject(ApplicationsApi)
  protected readonly unread = signal(0)

  constructor() {
    const refresh = () =>
      this.api
        .notificationSummary()
        .then((s) => this.unread.set(s.unread))
        .catch(() => undefined)
    void refresh()
    const timer = setInterval(refresh, 30000)
    inject(DestroyRef).onDestroy(() => clearInterval(timer))
  }
}
