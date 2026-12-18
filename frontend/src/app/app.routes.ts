import type { Routes } from '@angular/router'

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'tableau-de-bord' },
  { path: 'tableau-de-bord', title: 'ACIP — Tableau de bord', loadComponent: () => import('./dashboard/dashboard-page').then((m) => m.DashboardPage) },
  { path: 'profil', title: 'ACIP — Profil', loadComponent: () => import('./profile/profile-page').then((m) => m.ProfilePage) },
  { path: 'offres', title: 'ACIP — Offres', loadComponent: () => import('./offers/offers-page').then((m) => m.OffersPage) },
  { path: 'candidatures', title: 'ACIP — Candidatures', loadComponent: () => import('./applications/applications-page').then((m) => m.ApplicationsPage) },
  { path: 'candidatures/:id', title: 'ACIP — Candidature', loadComponent: () => import('./applications/applications-page').then((m) => m.ApplicationsPage) },
  { path: 'sources', title: 'ACIP — Sources', loadComponent: () => import('./sources/sources-page').then((m) => m.SourcesPage) },
  { path: 'agents', title: 'ACIP — Agents', loadComponent: () => import('./agents/agents-page').then((m) => m.AgentsPage) },
  { path: '**', redirectTo: 'tableau-de-bord' },
]
