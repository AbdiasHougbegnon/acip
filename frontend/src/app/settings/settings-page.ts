import { ChangeDetectionStrategy, Component } from '@angular/core'
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router'

/** Réglages : tout ce qui se configure une fois, à l'écart des écrans de tous les jours. */
@Component({
  selector: 'app-settings-page',
  imports: [RouterLink, RouterLinkActive, RouterOutlet],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="narrow">
      <h1 style="margin-bottom: 14px">Réglages</h1>
      <nav class="tabbar" aria-label="Réglages">
        <a routerLink="automatique" routerLinkActive="on">CV automatiques</a>
        <a routerLink="sources" routerLinkActive="on">Sources d'offres</a>
        <a routerLink="activite" routerLinkActive="on">Activité</a>
      </nav>
      <router-outlet />
    </div>
  `,
})
export class SettingsPage {}
