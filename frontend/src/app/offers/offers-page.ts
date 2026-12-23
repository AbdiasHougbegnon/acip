import { DatePipe } from '@angular/common'
import { ChangeDetectionStrategy, Component, DestroyRef, computed, effect, inject, input, linkedSignal, signal, untracked } from '@angular/core'
import { DomSanitizer } from '@angular/platform-browser'
import { Router, RouterLink } from '@angular/router'

import { OffersApi, type Condition, type CvVersion, type Level, type OfferDetail, type OfferSummary, type PrepGroup, type Prerequisite, type Prerequisites } from '../core/offers-api'
import { ContractFilter } from '../core/contract-filter'
import { CONTRACT_LABELS, matchesContract } from '../core/contracts'
import { errorMessage } from '../core/profile-api'
import { isWide } from '../core/screen'

type Tab = 'offre' | 'cv' | 'entretien' | 'profil'

const POLL_MS = 5000

const LEVEL_LABELS: Record<Level, string> = {
  EXACT: 'Acquis',
  PARTIEL: 'Partiel',
  INDIRECT: 'Piste voisine',
  ABSENT: 'Absent',
  INCONNU: 'À prouver',
}

const CONDITION_LABELS: Record<Condition['status'], string> = {
  OK: 'compatible',
  A_VERIFIER: 'à vérifier',
  INCOMPATIBLE: 'incompatible',
  INCONNU: 'inconnu',
}

const fold = (text: string) => text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase()

/** Offres : recherche et filtre par contrat, liste d'un côté, fiche de l'autre (l'offre, le CV, l'entretien, ton profil). */
@Component({
  selector: 'app-offers-page',
  imports: [ContractFilter, DatePipe, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './offers-page.html',
})
export class OffersPage {
  private readonly api = inject(OffersApi)
  private readonly sanitizer = inject(DomSanitizer)
  private readonly router = inject(Router)

  protected readonly adding = signal(false)
  /** Lien ou texte collé : l'un ou l'autre est reconnu tout seul. */
  protected readonly pasted = signal('')
  protected readonly busy = signal(false)
  protected readonly message = signal<{ kind: 'ok' | 'error'; text: string } | null>(null)

  protected readonly offers = signal<OfferSummary[]>([])
  protected readonly selected = signal<OfferDetail | null>(null)
  protected readonly loaded = signal(false)
  protected readonly query = signal('')
  protected readonly tab = signal<Tab>('offre')
  protected readonly tabs: { id: Tab; label: string }[] = [
    { id: 'offre', label: "L'offre" },
    { id: 'cv', label: 'CV et lettre' },
    { id: 'entretien', label: 'Entretien' },
    { id: 'profil', label: 'Ton profil' },
  ]
  protected readonly levelLabels = LEVEL_LABELS
  protected readonly conditionLabels = CONDITION_LABELS

  protected readonly cvs = signal<CvVersion[]>([])
  protected readonly cvSelected = signal<CvVersion | null>(null)
  protected readonly prep = signal<Prerequisites | null>(null)
  protected readonly prepGroups: { id: PrepGroup; label: string }[] = [
    { id: 'IMPERATIF', label: 'À maîtriser' },
    { id: 'APPROFONDIR', label: 'À approfondir' },
    { id: 'COMPLEMENTAIRE', label: 'En complément' },
  ]
  protected readonly cvPhoto = signal(true)
  protected readonly cvBusy = signal(false)
  /** L'aperçu ne se recharge que si l'adresse change, pas à chaque actualisation de la liste. */
  private readonly previewUrl = computed(() => {
    const cv = this.cvSelected()
    return cv?.cv ? this.api.cvFile(cv.id, 'pdf', this.cvPhoto(), false) : null
  })
  protected readonly cvPreview = computed(() => {
    const url = this.previewUrl()
    // Le CV à la largeur de la page, sans la colonne de miniatures du lecteur PDF.
    return url ? this.sanitizer.bypassSecurityTrustResourceUrl(`${url}#navpanes=0&view=FitH`) : null
  })
  protected readonly realCvs = computed(() => this.cvs().filter((c) => !c.lab && c.status !== 'FAILED'))
  protected readonly writing = computed(() => this.realCvs().find((c) => c.status !== 'READY') ?? null)
  /** Seulement ce que l'annonce précise : pas de ligne vide. */
  protected readonly facts = computed(() => {
    const a = this.selected()?.analysis
    return [
      { label: 'Début', value: a?.startDate },
      { label: 'Durée', value: a?.durationMonths ? `${a.durationMonths} mois` : null },
      { label: 'Rythme', value: a?.rhythm },
      { label: 'Niveau', value: a?.educationLevel },
      { label: 'Télétravail', value: a?.remote },
    ].filter((f) => !!f.value)
  })

  private poll: ReturnType<typeof setInterval> | null = null

  /** ?offre=<id> : ouvre directement la fiche (lien depuis une candidature ou une notification). */
  readonly offre = input<string>()

  /** ?contrat=STAGE : filtre gardé dans l'adresse, donc partagé avec les liens du tableau de bord. */
  readonly contrat = input<string>()
  protected readonly contractLabels = CONTRACT_LABELS
  private readonly matching = computed(() => {
    const words = fold(this.query()).split(/\s+/).filter(Boolean)
    return this.offers().filter((o) => {
      const text = fold(`${o.title ?? ''} ${o.company ?? ''} ${o.location ?? ''}`)
      return words.every((w) => text.includes(w))
    })
  })
  protected readonly matchingContracts = computed(() => this.matching().map((o) => o.contract))
  protected readonly filtered = computed(() => this.matching().filter((o) => matchesContract(o.contract, this.contrat())))

  /** Offre choisie (adresse ou clic) ; sinon, sur grand écran, la première de la liste. */
  protected readonly chosen = linkedSignal<string | null>(() => this.offre() ?? null)
  private readonly first = linkedSignal<string, string | null>({
    source: () => `${this.contrat() ?? ''} ${this.loaded()}`,
    computation: () => (isWide() ? (untracked(this.filtered)[0]?.id ?? null) : null),
  })
  protected readonly currentId = computed(() => this.chosen() ?? this.first())

  constructor() {
    inject(DestroyRef).onDestroy(() => this.stopPolling())
    void this.refresh()
    effect(() => {
      const id = this.currentId()
      untracked(() => void this.open(id))
    })
  }

  protected async refresh(): Promise<void> {
    try {
      this.offers.set(await this.api.list())
      this.loaded.set(true)
      const current = this.selected()
      if (current) {
        const fresh = this.offers().find((o) => o.id === current.offer.id)
        if (fresh && (fresh.status !== current.offer.status || fresh.matchStatus !== current.offer.matchStatus)) {
          const detail = await this.api.detail(fresh.id)
          if (this.currentId() === fresh.id) this.selected.set(detail)
        }
      }
      if (this.selected()) await this.refreshCvs()
      const generating = this.cvs().some((c) => ['GENERATING', 'EVALUATING', 'OPTIMIZING'].includes(c.status))
      if (generating || this.offers().some((o) => o.status === 'ANALYZING' || o.matchStatus === 'COMPUTING')) this.startPolling()
      else this.stopPolling()
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected select(id: string | null): void {
    this.chosen.set(id)
    if (!id) this.first.set(null)
    void this.router.navigate([], { queryParams: { offre: id }, queryParamsHandling: 'merge' })
    globalThis.scrollTo?.({ top: 0 })
  }

  protected setContract(filter: string): void {
    this.chosen.set(null)
    void this.router.navigate([], { queryParams: { contrat: filter || null, offre: null }, queryParamsHandling: 'merge' })
  }

  protected async submit(): Promise<void> {
    this.busy.set(true)
    this.message.set(null)
    try {
      const pasted = this.pasted().trim()
      const offer = /^https?:\/\/\S+$/i.test(pasted) ? await this.api.importUrl(pasted) : await this.api.importText(pasted)
      this.pasted.set('')
      await this.imported(offer)
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    } finally {
      this.busy.set(false)
    }
  }

  protected async upload(event: Event): Promise<void> {
    const input = event.target as HTMLInputElement
    const file = input.files?.[0]
    input.value = ''
    if (!file) return
    this.busy.set(true)
    try {
      await this.imported(await this.api.importFile(file))
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    } finally {
      this.busy.set(false)
    }
  }

  private async imported(offer: OfferSummary): Promise<void> {
    this.message.set({
      kind: 'ok',
      text: offer.status === 'ANALYZING'
        ? "Offre ajoutée. L'analyse prend quelques minutes."
        : 'Cette offre était déjà importée.',
    })
    this.adding.set(false)
    await this.refresh()
    this.select(offer.id)
  }

  private async open(id: string | null): Promise<void> {
    this.selected.set(null)
    this.cvs.set([])
    this.cvSelected.set(null)
    this.prep.set(null)
    this.tab.set('offre')
    if (!id) return
    try {
      const detail = await this.api.detail(id)
      if (this.currentId() !== id) return
      this.selected.set(detail)
      await this.refreshCvs()
      if (this.writing()) this.startPolling()
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected async reanalyze(offer: OfferSummary): Promise<void> {
    try {
      await this.api.reanalyze(offer.id)
      await this.refresh()
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected async remove(offer: OfferSummary): Promise<void> {
    if (!confirm(`Supprimer l'offre « ${offer.title ?? 'sans titre'} » et son analyse ?`)) return
    try {
      await this.api.delete(offer.id)
      this.select(null)
      await this.refresh()
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected label(offer: OfferSummary): string {
    return offer.title ?? (offer.status === 'ANALYZING' ? 'Analyse en cours…' : 'Offre sans titre')
  }

  private async refreshCvs(): Promise<void> {
    const offer = this.selected()
    if (!offer) return
    const [versions, prep] = await Promise.all([
      this.api.cvVersions(offer.offer.id),
      this.api.prerequisites(offer.offer.id).catch(() => null),
    ])
    if (this.currentId() !== offer.offer.id) return
    this.cvs.set(versions)
    const current = this.cvSelected()
    this.cvSelected.set(versions.find((v) => v.id === current?.id) ?? versions[0] ?? null)
    this.prep.set(prep)
  }

  protected pickCv(id: string): void {
    this.cvSelected.set(this.cvs().find((c) => c.id === id) ?? null)
  }

  protected prepItems(group: PrepGroup): Prerequisite[] {
    return this.prep()?.items.filter((i) => i.group === group) ?? []
  }

  protected async togglePrep(item: Prerequisite, done: boolean): Promise<void> {
    const offer = this.selected()
    if (!offer) return
    try {
      this.prep.set(await this.api.markPrerequisite(offer.offer.id, item.key, done))
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected async generateCv(lab = false): Promise<void> {
    const offer = this.selected()
    if (!offer) return
    this.cvBusy.set(true)
    try {
      const created = await this.api.generateCv(offer.offer.id, lab)
      this.cvSelected.set(created)
      await this.refreshCvs()
      this.startPolling()
      this.message.set({ kind: 'ok', text: 'ACIP écrit le CV et la lettre. Compte 10 à 20 minutes : tu peux quitter cette page.' })
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    } finally {
      this.cvBusy.set(false)
    }
  }

  protected cvStatusLabel(cv: CvVersion): string {
    switch (cv.status) {
      case 'GENERATING':
        return 'Rédaction en cours'
      case 'EVALUATING':
        return 'Vérification en cours'
      case 'OPTIMIZING':
        return 'Amélioration en cours'
      case 'READY':
        return cv.atsApplicable ? `${cv.atsPassed}/${cv.atsApplicable} tests` : 'prêt'
      default:
        return 'échec'
    }
  }

  protected cvFile(format: 'pdf' | 'docx', photo: boolean): string {
    const cv = this.cvSelected()
    return cv ? this.api.cvFile(cv.id, format, photo) : '#'
  }

  protected reportFile(): string {
    const cv = this.cvSelected()
    return cv ? this.api.reportFile(cv.id) : '#'
  }

  protected letterFile(format: 'pdf' | 'docx'): string {
    const cv = this.cvSelected()
    return cv ? this.api.letterFile(cv.id, format) : '#'
  }

  protected percent(value: number | null): string {
    return value === null ? 'inconnu' : `${value} %`
  }

  private startPolling(): void {
    this.poll ??= setInterval(() => void this.refresh(), POLL_MS)
  }

  private stopPolling(): void {
    if (this.poll) clearInterval(this.poll)
    this.poll = null
  }
}
