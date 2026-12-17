import type { Routes } from '@angular/router'

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'profil' },
  { path: 'profil', title: 'ACIP — Profil', loadComponent: () => import('./profile/profile-page').then((m) => m.ProfilePage) },
  { path: 'offres', title: 'ACIP — Offres', loadComponent: () => import('./offers/offers-page').then((m) => m.OffersPage) },
  { path: '**', redirectTo: 'profil' },
]
