import { inject } from '@angular/core'
import { Router, type Routes } from '@angular/router'

import type { ProfilePage } from './profile/profile-page'

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'tableau-de-bord' },
  { path: 'tableau-de-bord', title: 'ACIP — Accueil', loadComponent: () => import('./dashboard/dashboard-page').then((m) => m.DashboardPage) },
  {
    path: 'profil',
    title: 'ACIP — Profil',
    loadComponent: () => import('./profile/profile-page').then((m) => m.ProfilePage),
    canDeactivate: [(page: ProfilePage) => page.canLeave()],
  },
  { path: 'offres', title: 'ACIP — Offres', loadComponent: () => import('./offers/offers-page').then((m) => m.OffersPage) },
  { path: 'candidatures', title: 'ACIP — Candidatures', loadComponent: () => import('./applications/applications-page').then((m) => m.ApplicationsPage) },
  // Liens des notifications : le dossier s'ouvre à côté de la liste.
  { path: 'candidatures/:id', redirectTo: (r) => inject(Router).createUrlTree(['/candidatures'], { queryParams: { dossier: r.params['id'] } }) },
  {
    path: 'reglages',
    loadComponent: () => import('./settings/settings-page').then((m) => m.SettingsPage),
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'automatique' },
      { path: 'automatique', title: 'ACIP — Génération automatique', loadComponent: () => import('./automatic/automatic-page').then((m) => m.AutomaticPage) },
      { path: 'sources', title: 'ACIP — Sources', loadComponent: () => import('./sources/sources-page').then((m) => m.SourcesPage) },
      { path: 'activite', title: 'ACIP — Activité', loadComponent: () => import('./agents/agents-page').then((m) => m.AgentsPage) },
    ],
  },
  { path: 'automatique', redirectTo: 'reglages/automatique' },
  { path: 'sources', redirectTo: 'reglages/sources' },
  { path: 'agents', redirectTo: 'reglages/activite' },
  { path: '**', redirectTo: 'tableau-de-bord' },
]
