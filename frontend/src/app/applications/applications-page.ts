import { DatePipe } from '@angular/common'
import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, input, signal } from '@angular/core'
import { Router, RouterLink } from '@angular/router'

import { ApplicationsApi, STATUS_LABELS, type Application, type ApplicationEvent, type ApplicationStatus } from '../core/applications-api'
import { OffersApi } from '../core/offers-api'
import { errorMessage } from '../core/profile-api'

const POLL_MS = 10000

/**
 * Candidatures : demandes d'approbation (compte à rebours de 35 min), décisions, envoi déclaré, réponses, historique.
 * « Valider » approuve le dossier (documents figés) ; le worker l'envoie ensuite dans Chrome si rien ne bloque.
 */
@Component({
  selector: 'app-applications-page',
  imports: [DatePipe, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Candidatures</h1>
    @if (message(); as m) { <div class="notice" [class.error]="m.kind === 'error'">{{ m.text }}</div> }
    <section class="card">
      <div class="row-actions">
        <label class="field">Statut
          <select [value]="filter()" (change)="filter.set($any($event.target).value)">
            <option value="">Tous</option>
            @for (s of statuses; track s) { <option [value]="s">{{ labels[s] }}</option> }
          </select>
        </label>
      </div>
      <table class="grid-table">
        <thead><tr><th>Entreprise</th><th>Poste</th><th>Lieu</th><th>Adéquation</th><th>ATS</th><th>Statut</th><th>Échéance</th></tr></thead>
        <tbody>
          @for (a of filtered(); track a.id) {
            <tr class="clickable" [class.selected]="a.id === selected()?.id" (click)="select(a)">
              <td>{{ a.offerCompany ?? '—' }}</td>
              <td>{{ a.offerTitle ?? '—' }}</td>
              <td>{{ a.offerLocation ?? '—' }}</td>
              <td>{{ a.fit ?? '—' }}</td>
              <td>{{ a.atsPassed }}/{{ a.atsApplicable }}</td>
              <td><span class="badge">{{ labels[a.status] }}</span></td>
              <td>{{ a.status === 'PENDING_APPROVAL' ? remaining(a) : '' }}</td>
            </tr>
          } @empty {
            <tr><td colspan="7" class="muted">Aucune candidature. Un dossier prêt (CV et lettre testés) crée ici une demande d'approbation.</td></tr>
          }
        </tbody>
      </table>
    </section>

    @if (selected(); as a) {
      <section class="card" id="application-detail">
        <h2>{{ a.offerTitle }} <span class="muted">{{ a.offerCompany }}</span></h2>
        <p><span class="badge">{{ labels[a.status] }}</span>
          @if (a.status === 'PENDING_APPROVAL') { <b class="countdown"> {{ remaining(a) }}</b> avant expiration. Sans décision, rien n'est envoyé. }
        </p>
        <p class="small">CV v{{ a.cvVersion }} · tests ATS {{ a.atsPassed }}/{{ a.atsApplicable }} · adéquation {{ a.fit ?? '—' }} · priorité {{ a.priority ?? '—' }}
          @if (a.offerUrl) { · <a [href]="a.offerUrl" target="_blank" rel="noopener noreferrer">offre originale</a> }
          · <a [routerLink]="'/offres'" [queryParams]="{ offre: a.offerId }">fiche de l'offre</a></p>
        <div class="row-actions">
          <a [href]="offersApi.cvFile(a.cvVersionId, 'pdf', true)">CV (PDF)</a>
          <a [href]="offersApi.cvFile(a.cvVersionId, 'docx', true)">CV (DOCX)</a>
          <a [href]="offersApi.letterFile(a.cvVersionId, 'pdf')">Lettre (PDF)</a>
          <a [href]="offersApi.reportFile(a.cvVersionId)">Rapport ATS</a>
        </div>
        <label class="field">Note (facultative)<input type="text" [value]="note()" (input)="note.set($any($event.target).value)" /></label>
        <div class="row-actions">
          @if (canDecide(a)) {
            <button type="button" class="primary" [disabled]="busy()" (click)="validate(a)">Valider</button>
            @if (a.status === 'PENDING_APPROVAL') { <button type="button" [disabled]="busy()" (click)="act(a, 'hold')">Mettre en attente</button> }
            <button type="button" [disabled]="busy()" (click)="act(a, 'correction')">Demander une correction</button>
            <button type="button" [disabled]="busy()" (click)="act(a, 'reject')">Refuser</button>
          }
          @if (a.status === 'APPROVED') {
            @switch (a.submissionState) {
              @case ('QUEUED') { <p class="status pending">Envoi en cours dans Chrome (profil ACIP) : ouverture de l'offre, remplissage, envoi si rien ne bloque.</p> }
              @case ('NEEDS_USER') { <p class="status pending">À finir par toi : {{ a.submissionReport?.reason }} @if (a.submissionReport?.filled?.length) { (déjà rempli : {{ a.submissionReport?.filled?.join(', ') }}) }</p> }
              @case ('FAILED') { <p class="status failed">Envoi automatique impossible : {{ a.submissionReport?.reason }}</p> }
            }
            @if (a.submissionState !== 'QUEUED' && a.offerUrl) { <button type="button" [disabled]="busy()" (click)="submitInChrome(a)">Relancer l'envoi dans Chrome</button> }
            @if (a.offerUrl) { <a [href]="a.offerUrl" target="_blank" rel="noopener noreferrer">Ouvrir l'offre</a> }
            <label class="field">Preuve d'envoi<input type="text" placeholder="Accusé de réception, numéro…" [value]="proof()" (input)="proof.set($any($event.target).value)" /></label>
            <button type="button" class="primary" [disabled]="busy()" (click)="submitted(a)">J'ai envoyé la candidature</button>
            <button type="button" [disabled]="busy()" (click)="act(a, 'reject')">Annuler</button>
          }
          @if (a.status === 'SUBMITTED' || a.status === 'REPLIED' || a.status === 'INTERVIEW') {
            <button type="button" [disabled]="busy()" (click)="respond(a, 'REPLIED')">Réponse reçue</button>
            <button type="button" [disabled]="busy()" (click)="respond(a, 'INTERVIEW')">Entretien obtenu</button>
            <button type="button" [disabled]="busy()" (click)="respond(a, 'CLOSED')">Clore</button>
          }
        </div>
        @if (a.submittedAt) { <p class="small">Envoyée le {{ a.submittedAt | date: 'medium' }} ({{ a.submissionChannel }}) @if (a.submissionProof) { : {{ a.submissionProof }} }</p> }
        @if (a.outcome) { <p class="small">Dernière réponse : {{ a.outcome }}</p> }
        <h3>Historique</h3>
        <ul class="small">
          @for (e of events(); track e.id) { <li>{{ e.createdAt | date: 'medium' }} : {{ e.type }} @if (e.data['note']) { ({{ e.data['note'] }}) }</li> }
        </ul>
      </section>
    }
  `,
})
export class ApplicationsPage {
  private readonly api = inject(ApplicationsApi)
  protected readonly offersApi = inject(OffersApi)
  private readonly router = inject(Router)
  readonly id = input<string>()
  protected readonly labels = STATUS_LABELS
  protected readonly statuses = Object.keys(STATUS_LABELS) as ApplicationStatus[]
  protected readonly applications = signal<Application[]>([])
  protected readonly selectedId = signal<string | null>(null)
  protected readonly events = signal<ApplicationEvent[]>([])
  protected readonly filter = signal('')
  protected readonly note = signal('')
  protected readonly proof = signal('')
  protected readonly busy = signal(false)
  protected readonly now = signal(Date.now())
  protected readonly message = signal<{ kind: 'info' | 'error'; text: string } | null>(null)
  protected readonly filtered = computed(() =>
    this.filter() ? this.applications().filter((a) => a.status === this.filter()) : this.applications(),
  )
  protected readonly selected = computed(() => this.applications().find((a) => a.id === this.selectedId()) ?? null)

  constructor() {
    void this.load(true)
    const timer = setInterval(() => void this.load(false), POLL_MS)
    const clock = setInterval(() => this.now.set(Date.now()), 1000)
    inject(DestroyRef).onDestroy(() => {
      clearInterval(timer)
      clearInterval(clock)
    })
  }

  private async load(first: boolean): Promise<void> {
    try {
      this.applications.set(await this.api.list())
      if (first && this.id()) await this.select({ id: this.id()! } as Application)
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected async select(a: Application): Promise<void> {
    this.selectedId.set(a.id)
    this.events.set(await this.api.events(a.id).catch(() => []))
  }

  protected canDecide(a: Application): boolean {
    return a.status === 'PENDING_APPROVAL' || a.status === 'ON_HOLD' || a.status === 'EXPIRED'
  }

  protected remaining(a: Application): string {
    if (!a.approvalDeadline) return ''
    const ms = new Date(a.approvalDeadline).getTime() - this.now()
    if (ms <= 0) return 'expiré'
    const m = Math.floor(ms / 60000)
    const s = Math.floor((ms % 60000) / 1000)
    return `${m} min ${String(s).padStart(2, '0')} s`
  }

  /** « Valider » : approuve (documents figés) ; le worker ouvre alors l'offre dans Chrome et remplit le formulaire. */
  protected validate(a: Application): Promise<boolean> {
    return this.run(
      () => this.api.act(a.id, 'approve', this.note()),
      "Candidature approuvée : documents figés. Chrome s'ouvre sur l'offre et le formulaire est rempli.",
    )
  }

  protected act(a: Application, action: 'reject' | 'hold' | 'correction'): Promise<boolean> {
    const texts = { reject: 'Candidature refusée.', hold: 'Mise en attente : le délai est suspendu.', correction: 'Correction demandée : une nouvelle version du dossier est en cours.' }
    return this.run(() => this.api.act(a.id, action, this.note()), texts[action])
  }

  protected submitInChrome(a: Application): Promise<boolean> {
    return this.run(() => this.api.submitInChrome(a.id), 'Envoi relancé dans Chrome.')
  }

  protected submitted(a: Application): Promise<boolean> {
    return this.run(() => this.api.submitted(a.id, 'MANUEL', this.proof()), 'Envoi enregistré.')
  }

  protected respond(a: Application, kind: 'REPLIED' | 'INTERVIEW' | 'CLOSED'): Promise<boolean> {
    return this.run(() => this.api.response(a.id, kind, this.note()), 'Suivi mis à jour.')
  }

  private async run(action: () => Promise<Application>, text: string): Promise<boolean> {
    this.busy.set(true)
    try {
      const updated = await action()
      this.message.set({ kind: 'info', text })
      this.note.set('')
      await this.load(false)
      await this.select(updated)
      return true
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
      return false
    } finally {
      this.busy.set(false)
    }
  }
}
