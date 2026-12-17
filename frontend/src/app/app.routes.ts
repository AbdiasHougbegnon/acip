import type { Routes } from '@angular/router'

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'profil' },
  { path: 'profil', title: 'ACIP — Profil', loadComponent: () => import('./profile/profile-page').then((m) => m.ProfilePage) },
  { path: '**', redirectTo: 'profil' },
]
