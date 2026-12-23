import { DatePipe } from '@angular/common'
import { ChangeDetectionStrategy, Component, DestroyRef, computed, effect, inject, input, linkedSignal, signal, untracked } from '@angular/core'
import { DomSanitizer } from '@angular/platform-browser'
import { Router, RouterLink } from '@angular/router'

import { ApplicationsApi, STATUS_LABELS, type Application, type ApplicationEvent, type ApplicationStatus } from '../core/applications-api'
import { ContractFilter } from '../core/contract-filter'
import { CONTRACT_LABELS, matchesContract } from '../core/contracts'
import { OffersApi, type CvVersion } from '../core/offers-api'
import { errorMessage } from '../core/profile-api'
import { isWide } from '../core/screen'

const POLL_MS = 10000

type View = 'A_VALIDER' | 'EN_COURS' | 'ENVOYEES' | 'ARCHIVES' | 'TOUTES'
type Tab = 'cv' | 'lettre' | 'ajouts' | 'suivi'

const VIEWS: { id: View; label: string; statuses?: ApplicationStatus[] }[] = [
  { id: 'A_VALIDER', label: 'À valider', statuses: ['PENDING_APPROVAL', 'ON_HOLD'] },
  { id: 'EN_COURS', label: 'En cours', statuses: ['APPROVED', 'CORRECTION_REQUESTED'] },
  { id: 'ENVOYEES', label: 'Envoyées', statuses: ['SUBMITTED', 'REPLIED', 'INTERVIEW'] },
  { id: 'ARCHIVES', label: 'Archives', statuses: ['REJECTED', 'EXPIRED', 'CLOSED'] },
  { id: 'TOUTES', label: 'Toutes' },
]

const EVENT_LABELS: Record<string, string> = {
  APPROVAL_REQUESTED: 'Dossier prêt',
  APPROVAL_REMINDER: 'Rappel envoyé',
  APPROVAL_EXPIRED: 'Délai écoulé',
  APPLICATION_APPROVED: 'Validé',
  APPLICATION_REJECTED: 'Refusé',
  APPLICATION_ON_HOLD: 'Mis de côté',
  CORRECTION_REQUESTED: 'Nouvelle version demandée',
  REGENERATION_STARTED: 'Nouvelle version en cours',
  SUBMISSION_STARTED: 'Envoi lancé dans Chrome',
  SUBMISSION_NEEDS_USER: "L'envoi attend une action de ta part",
  SUBMISSION_FAILED: "L'envoi a échoué",
  APPLICATION_SUBMITTED: 'Envoyé',
  REPLACED_BY_NEW_VERSION: 'Remplacé par une nouvelle version',
  DELEGATED_APPROVAL: 'Validé automatiquement selon tes règles',
  INTERVIEW_DETECTED: 'Entretien repéré dans tes e-mails',
  RESPONSE_REPLIED: 'Réponse reçue',
  RESPONSE_INTERVIEW: 'Entretien obtenu',
  RESPONSE_CLOSED: 'Clos',
}

/**
 * Candidatures : la liste d'un côté, le dossier de l'autre. « Valider » approuve le dossier (documents figés) ; le
 * worker l'envoie ensuite dans Chrome si rien ne bloque.
 */
@Component({
  selector: 'app-applications-page',
  imports: [ContractFilter, DatePipe, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './applications-page.html',
})
export class ApplicationsPage {
  private readonly api = inject(ApplicationsApi)
  protected readonly offersApi = inject(OffersApi)
  private readonly router = inject(Router)
  private readonly sanitizer = inject(DomSanitizer)

  /** ?contrat=, ?statut= et ?dossier= : tout est dans l'adresse, donc le bouton « retour » du navigateur marche. */
  readonly contrat = input<string>()
  readonly statut = input<string>()
  readonly dossier = input<string>()
  /** ?offre= : dossier le plus récent de cette offre (lien depuis la fiche de l'offre). */
  readonly offre = input<string>()

  protected readonly views = VIEWS
  protected readonly contractLabels = CONTRACT_LABELS
  protected readonly labels = STATUS_LABELS
  protected readonly applications = signal<Application[]>([])
  protected readonly loaded = signal(false)
  protected readonly events = signal<ApplicationEvent[]>([])
  protected readonly version = signal<CvVersion | null>(null)
  protected readonly tab = signal<Tab>('cv')
  protected readonly note = signal('')
  protected readonly proof = signal('')
  protected readonly busy = signal(false)
  protected readonly now = signal(Date.now())
  protected readonly message = signal<{ kind: 'info' | 'error'; text: string } | null>(null)

  protected readonly view = computed(() => VIEWS.find((v) => v.id === this.statut()) ?? VIEWS[0])
  /** Sans les anciennes versions remplacées par un dossier plus récent de la même offre. */
  private readonly current = computed(() =>
    this.applications().filter(
      (a) =>
        !['EXPIRED', 'CORRECTION_REQUESTED'].includes(a.status) ||
        !this.applications().some((b) => b.offerId === a.offerId && (b.cvVersion ?? 0) > (a.cvVersion ?? 0)),
    ),
  )
  private readonly inView = computed(() => this.current().filter((a) => this.belongs(a, this.view().id)))
  protected readonly inViewContracts = computed(() => this.inView().map((a) => a.contract))
  protected readonly filtered = computed(() => this.inView().filter((a) => matchesContract(a.contract, this.contrat())))

  /** Dossier choisi (adresse ou clic) ; sinon, sur grand écran, le premier de la liste. */
  protected readonly chosen = linkedSignal<string | null>(
    () => this.dossier() ?? this.current().filter((a) => a.offerId === this.offre()).sort((a, b) => (b.cvVersion ?? 0) - (a.cvVersion ?? 0))[0]?.id ?? null,
  )
  private readonly first = linkedSignal<string, string | null>({
    source: () => `${this.view().id} ${this.contrat() ?? ''} ${this.loaded()}`,
    computation: () => (isWide() ? (untracked(this.filtered)[0]?.id ?? null) : null),
  })
  protected readonly selected = computed(() => this.applications().find((a) => a.id === (this.chosen() ?? this.first())) ?? null)
  private readonly selectedId = computed(() => this.selected()?.id ?? null)
  private readonly pdfUrl = computed(() => {
    const cv = this.selected()?.cvVersionId
    return cv ? this.offersApi.cvFile(cv, 'pdf', true, false) : null
  })
  protected readonly pdf = computed(() => {
    const url = this.pdfUrl()
    // Le CV à la largeur de la page, sans la colonne de miniatures du lecteur PDF.
    return url ? this.sanitizer.bypassSecurityTrustResourceUrl(`${url}#navpanes=0&view=FitH`) : null
  })

  constructor() {
    void this.load()
    effect(() => {
      const id = this.selectedId()
      if (id) untracked(() => void this.opened(id))
    })
    const timer = setInterval(() => void this.load(), POLL_MS)
    const clock = setInterval(() => {
      if (this.selected()?.approvalDeadline) this.now.set(Date.now())
    }, 1000)
    inject(DestroyRef).onDestroy(() => {
      clearInterval(timer)
      clearInterval(clock)
    })
  }

  private async load(): Promise<void> {
    try {
      this.applications.set(await this.api.list())
      this.loaded.set(true)
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  private async opened(id: string): Promise<void> {
    this.tab.set('cv')
    this.note.set('')
    this.proof.set('')
    this.version.set(null)
    this.events.set([])
    const application = this.selected()
    if (!application) return
    const [events, versions] = await Promise.all([
      this.api.events(id).catch(() => []),
      this.offersApi.cvVersions(application.offerId).catch(() => []),
    ])
    if (this.selectedId() !== id) return
    this.events.set(events)
    this.version.set(versions.find((v) => v.id === application.cvVersionId) ?? null)
  }

  private belongs(a: Application, view: View): boolean {
    return VIEWS.find((v) => v.id === view)!.statuses?.includes(a.status) ?? true
  }

  protected countIn(view: View): number {
    return this.current().filter((a) => this.belongs(a, view)).length
  }

  protected eventLabel(type: string): string {
    return EVENT_LABELS[type] ?? type.charAt(0) + type.slice(1).toLowerCase().replaceAll('_', ' ')
  }

  protected select(id: string | null): void {
    this.chosen.set(id)
    if (!id) this.first.set(null)
    void this.router.navigate([], { queryParams: { dossier: id, offre: null }, queryParamsHandling: 'merge' })
    globalThis.scrollTo?.({ top: 0 })
  }

  protected setFilter(queryParams: { contrat?: string | null; statut?: string | null }): void {
    this.chosen.set(null)
    void this.router.navigate([], { queryParams: { ...queryParams, dossier: null, offre: null }, queryParamsHandling: 'merge' })
  }

  protected canDecide(a: Application): boolean {
    return a.status === 'PENDING_APPROVAL' || a.status === 'ON_HOLD' || a.status === 'EXPIRED'
  }

  protected remaining(a: Application): string {
    if (!a.approvalDeadline) return ''
    const ms = new Date(a.approvalDeadline).getTime() - this.now()
    if (ms <= 0) return 'délai écoulé'
    return `${Math.floor(ms / 60000)} min ${String(Math.floor((ms % 60000) / 1000)).padStart(2, '0')} s`
  }

  /** « Valider » : approuve (documents figés) ; le worker ouvre alors l'offre dans Chrome et remplit le formulaire. */
  protected validate(a: Application): Promise<void> {
    return this.run(() => this.api.act(a.id, 'approve', this.note()), "Validé. Chrome s'ouvre sur l'offre et remplit le formulaire.")
  }

  protected act(a: Application, action: 'reject' | 'hold' | 'correction'): Promise<void> {
    const texts = { reject: 'Candidature refusée.', hold: 'Mis de côté.', correction: 'ACIP écrit une nouvelle version du dossier.' }
    return this.run(() => this.api.act(a.id, action, this.note()), texts[action])
  }

  protected submitInChrome(a: Application): Promise<void> {
    return this.run(() => this.api.submitInChrome(a.id), 'Envoi relancé dans Chrome.')
  }

  protected submitted(a: Application): Promise<void> {
    return this.run(() => this.api.submitted(a.id, 'MANUEL', this.proof()), 'Envoi enregistré.')
  }

  protected respond(a: Application, kind: 'REPLIED' | 'INTERVIEW' | 'CLOSED'): Promise<void> {
    return this.run(() => this.api.response(a.id, kind, this.note()), 'Suivi mis à jour.')
  }

  private async run(action: () => Promise<Application>, text: string): Promise<void> {
    this.busy.set(true)
    try {
      const updated = await action()
      this.message.set({ kind: 'info', text })
      this.note.set('')
      this.select(updated.id)
      await this.load()
      this.events.set(await this.api.events(updated.id).catch(() => []))
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    } finally {
      this.busy.set(false)
    }
  }
}
