import { DatePipe } from '@angular/common'
import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, input, signal } from '@angular/core'

import { DomSanitizer, type SafeResourceUrl } from '@angular/platform-browser'

import { OffersApi, type Condition, type CvVersion, type Level, type OfferDetail, type OfferSummary, type PrepGroup, type Prerequisite, type Prerequisites } from '../core/offers-api'
import { errorMessage } from '../core/profile-api'

type ImportMode = 'text' | 'url' | 'file'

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

const CATEGORY_LABELS: Record<string, string> = {
  TECHNIQUE: 'Technique',
  COMPORTEMENTALE: 'Savoir-être',
  DIPLOME: 'Diplôme',
  LANGUE: 'Langue',
  EXPERIENCE: 'Expérience',
  AUTRE: 'Autre',
}

/** Offres : import (texte collé, page web, fichier), liste, analyse détaillée par la Crew « Job Intelligence ». */
@Component({
  selector: 'app-offers-page',
  imports: [DatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './offers-page.html',
})
export class OffersPage {
  private readonly api = inject(OffersApi)
  private readonly sanitizer = inject(DomSanitizer)

  protected readonly mode = signal<ImportMode>('text')
  protected readonly text = signal('')
  protected readonly url = signal('')
  protected readonly busy = signal(false)
  protected readonly message = signal<{ kind: 'ok' | 'error'; text: string } | null>(null)

  protected readonly offers = signal<OfferSummary[]>([])
  protected readonly selected = signal<OfferDetail | null>(null)
  protected readonly showText = signal(false)
  protected readonly categoryLabels = CATEGORY_LABELS
  protected readonly levelLabels = LEVEL_LABELS
  protected readonly conditionLabels = CONDITION_LABELS
  protected readonly levels: Level[] = ['EXACT', 'PARTIEL', 'INDIRECT', 'ABSENT', 'INCONNU']

  protected readonly cvs = signal<CvVersion[]>([])
  protected readonly cvSelected = signal<CvVersion | null>(null)
  protected readonly prep = signal<Prerequisites | null>(null)
  protected readonly prepGroups: { id: PrepGroup; label: string }[] = [
    { id: 'IMPERATIF', label: 'À maîtriser impérativement' },
    { id: 'APPROFONDIR', label: 'À approfondir' },
    { id: 'COMPLEMENTAIRE', label: 'Connaissances complémentaires' },
  ]
  protected readonly cvPhoto = signal(true)
  protected readonly cvBusy = signal(false)
  protected readonly cvPreview = computed<SafeResourceUrl | null>(() => {
    const cv = this.cvSelected()
    if (!cv || !cv.cv) return null
    return this.sanitizer.bypassSecurityTrustResourceUrl(this.api.cvFile(cv.id, 'pdf', this.cvPhoto(), false))
  })
  protected readonly cvBlocking = computed(() => this.cvSelected()?.cv?.checks.filter((c) => c.level === 'BLOQUANT') ?? [])

  protected readonly mandatoryCount = computed(
    () => this.selected()?.analysis?.requirements.filter((r) => r.mandatory).length ?? 0,
  )

  private poll: ReturnType<typeof setInterval> | null = null

  /** ?offre=<id> : ouvre directement la fiche (lien depuis une candidature ou une notification). */
  readonly offre = input<string>()

  constructor() {
    inject(DestroyRef).onDestroy(() => this.stopPolling())
    void this.refresh().then(() => {
      const wanted = this.offers().find((o) => o.id === this.offre())
      if (wanted) void this.open(wanted)
    })
  }

  protected async refresh(): Promise<void> {
    try {
      this.offers.set(await this.api.list())
      const current = this.selected()
      if (current) {
        const fresh = this.offers().find((o) => o.id === current.offer.id)
        if (fresh && (fresh.status !== current.offer.status || fresh.matchStatus !== current.offer.matchStatus)) {
          await this.open(fresh, false)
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

  protected async submit(): Promise<void> {
    this.busy.set(true)
    this.message.set(null)
    try {
      const offer = this.mode() === 'url' ? await this.api.importUrl(this.url()) : await this.api.importText(this.text())
      this.text.set('')
      this.url.set('')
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
        ? "Offre importée. L'analyse tourne sur ton PC : compte quelques minutes."
        : 'Cette offre était déjà importée.',
    })
    await this.refresh()
    await this.open(offer)
  }

  protected async open(offer: OfferSummary, scroll = true): Promise<void> {
    try {
      this.selected.set(await this.api.detail(offer.id))
      if (!scroll) return
      this.cvSelected.set(null)
      await this.refreshCvs()
      this.showText.set(false)
      setTimeout(() => globalThis.document?.getElementById('offer-detail')?.scrollIntoView({ behavior: 'smooth', block: 'start' }))
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected async reanalyze(offer: OfferSummary): Promise<void> {
    try {
      await this.api.reanalyze(offer.id)
      await this.refresh()
      await this.open(offer)
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected async remove(offer: OfferSummary): Promise<void> {
    if (!confirm(`Supprimer l'offre « ${offer.title ?? 'sans titre'} » et son analyse ?`)) return
    try {
      await this.api.delete(offer.id)
      if (this.selected()?.offer.id === offer.id) this.selected.set(null)
      await this.refresh()
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected label(offer: OfferSummary): string {
    return offer.title ?? (offer.status === 'ANALYZING' ? 'Analyse en cours…' : 'Offre sans titre')
  }

  protected keywordSize(weight: number): string {
    return weight >= 8 ? 'kw-strong' : weight >= 5 ? 'kw-medium' : 'kw-light'
  }

  private async refreshCvs(): Promise<void> {
    const offer = this.selected()
    if (!offer) return
    const versions = await this.api.cvVersions(offer.offer.id)
    this.cvs.set(versions)
    const current = this.cvSelected()
    this.cvSelected.set(versions.find((v) => v.id === current?.id) ?? versions[0] ?? null)
    this.prep.set(await this.api.prerequisites(offer.offer.id).catch(() => null))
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
      this.message.set({ kind: 'ok', text: 'Génération lancée : rédaction, 10 tests ATS puis jusqu\'à 3 optimisations, sur ton PC. Compte 10 à 30 minutes.' })
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    } finally {
      this.cvBusy.set(false)
    }
  }

  protected cvStatusLabel(cv: CvVersion): string {
    switch (cv.status) {
      case 'GENERATING':
        return 'rédaction…'
      case 'EVALUATING':
        return `tests ATS, cycle ${cv.cycle}…`
      case 'OPTIMIZING':
        return `optimisation ${cv.cycle + 1}/3…`
      case 'READY':
        return cv.atsApplicable ? `${cv.atsPassed}/${cv.atsApplicable} tests` : 'prêt'
      case 'BLOCKED':
        return 'bloqué'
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

  protected scoreClass(value: number | null): string {
    if (value === null) return 'score'
    return value >= 65 ? 'score good' : value >= 40 ? 'score mid' : 'score low'
  }

  private startPolling(): void {
    this.poll ??= setInterval(() => void this.refresh(), POLL_MS)
  }

  private stopPolling(): void {
    if (this.poll) clearInterval(this.poll)
    this.poll = null
  }
}
