import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core'
import { RouterLink } from '@angular/router'

import { ApplicationsApi, type Application, type Dashboard } from '../core/applications-api'
import { offline } from '../core/connection'
import { CONTRACT_LABELS } from '../core/contracts'
import { errorMessage } from '../core/profile-api'

const POLL_MS = 15000
const SHOWN = 5

type Figure = { key: keyof Dashboard; one: string; many: string; link: string; params?: Record<string, string> }

/** Accueil : d'abord ce qui attend une décision, puis les offres par contrat et le suivi. */
@Component({
  selector: 'app-dashboard-page',
  imports: [RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="narrow stack">
      @if (error() && !offline()) { <div class="notice error" role="alert">{{ error() }}</div> }
      @if (!counts() && !error() && !offline()) { <p class="muted">Chargement…</p> }
      @if (counts(); as c) {
        <h1>{{ headline() }}</h1>
        @if (waiting().length) {
          <section class="card">
            <ul class="rows">
              @for (a of waiting().slice(0, max); track a.id) {
                <li><a class="row row-flex" routerLink="/candidatures" [queryParams]="{ dossier: a.id }">
                  <span class="grow"><span class="row-title">{{ a.offerTitle ?? 'Offre sans titre' }}</span><span class="row-sub">{{ a.offerCompany ?? 'Entreprise non précisée' }}</span></span>
                  <span class="pill">{{ labels[a.contract] }}</span>
                </a></li>
              }
            </ul>
            <p class="actions" style="margin-top: 14px"><a class="primary" routerLink="/candidatures">{{ waiting().length > max ? 'Voir les ' + waiting().length + ' dossiers' : 'Relire et valider' }}</a></p>
          </section>
        } @else {
          <section class="card empty">
            <p>ACIP te préviendra dès qu'un CV et une lettre seront prêts.</p>
            <a routerLink="/reglages/automatique">Choisir les offres à préparer</a>
          </section>
        }
        @if (c.inProgress) { <p class="muted">ACIP prépare {{ c.inProgress }} {{ c.inProgress > 1 ? 'autres dossiers' : 'autre dossier' }} en ce moment.</p> }
        <section class="card">
          <h2>Offres</h2>
          <div class="figures">
            @for (f of offers; track f.key) { <a [routerLink]="f.link" [queryParams]="f.params"><b>{{ c[f.key] }}</b> {{ c[f.key] > 1 ? f.many : f.one }}</a> }
          </div>
        </section>
        <section class="card">
          <h2>Suivi</h2>
          <div class="figures">
            @for (f of followUp; track f.key) { <a [routerLink]="f.link" [queryParams]="f.params"><b>{{ c[f.key] }}</b> {{ c[f.key] > 1 ? f.many : f.one }}</a> }
          </div>
        </section>
      }
    </div>
  `,
})
export class DashboardPage {
  private readonly api = inject(ApplicationsApi)
  protected readonly max = SHOWN
  protected readonly labels = CONTRACT_LABELS
  protected readonly counts = signal<Dashboard | null>(null)
  protected readonly waiting = signal<Application[]>([])
  protected readonly error = signal<string | null>(null)
  protected readonly headline = computed(() => {
    const n = this.waiting().length
    return n === 0 ? "Rien à valider pour l'instant" : n === 1 ? "1 dossier t'attend" : `${n} dossiers t'attendent`
  })
  protected readonly offers: Figure[] = [
    { key: 'internships', one: 'stage', many: 'stages', link: '/offres', params: { contrat: 'STAGE' } },
    { key: 'apprenticeships', one: 'alternance', many: 'alternances', link: '/offres', params: { contrat: 'ALTERNANCE' } },
    { key: 'jobs', one: 'emploi', many: 'emplois', link: '/offres', params: { contrat: 'EMPLOI' } },
    { key: 'permanent', one: 'en CDI', many: 'en CDI', link: '/offres', params: { contrat: 'CDI' } },
  ]
  protected readonly followUp: Figure[] = [
    { key: 'submitted', one: 'candidature envoyée', many: 'candidatures envoyées', link: '/candidatures', params: { statut: 'ENVOYEES' } },
    { key: 'responses', one: 'réponse', many: 'réponses', link: '/candidatures', params: { statut: 'ENVOYEES' } },
    { key: 'interviews', one: 'entretien', many: 'entretiens', link: '/candidatures', params: { statut: 'ENVOYEES' } },
  ]

  protected readonly offline = offline

  constructor() {
    void this.load()
    const timer = setInterval(() => void this.load(), POLL_MS)
    inject(DestroyRef).onDestroy(() => clearInterval(timer))
  }

  private async load(): Promise<void> {
    try {
      const [counts, applications] = await Promise.all([this.api.dashboard(), this.api.list()])
      this.waiting.set(applications.filter((a) => a.status === 'PENDING_APPROVAL' || a.status === 'ON_HOLD'))
      this.counts.set(counts)
      this.error.set(null)
    } catch (error) {
      this.error.set(errorMessage(error))
    }
  }
}
