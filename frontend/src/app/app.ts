import { Component } from '@angular/core'
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router'

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  template: `
    <nav class="topbar">
      <span class="brand">ACIP</span>
      <a routerLink="/profil" routerLinkActive="current">Profil</a>
      <span class="soon" title="Étapes suivantes">Offres · Candidatures · Tableau de bord</span>
    </nav>
    <div class="container"><router-outlet /></div>
  `,
})
export class App {}
