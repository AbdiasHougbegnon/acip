import { HttpErrorResponse } from '@angular/common/http'
import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core'
import { DatePipe, NgTemplateOutlet } from '@angular/common'

import { IDENTITY_FIELDS, LIST_SPECS, PREFERENCE_FIELDS } from '../core/fields'
import { mergeAll, mergeSection } from '../core/merge'
import { ProfileApi, errorMessage } from '../core/profile-api'
import {
  LIST_SECTIONS,
  emptyProfile,
  type Check,
  type DocumentKind,
  type Extraction,
  type ListSection as ListSectionKey,
  type ProfileData,
  type ProfileDocument,
  type Question,
  type Section,
} from '../core/types'
import { FieldEditor } from './field-editor'
import { ListSection } from './list-section'

const POLL_MS = 5000

type Tab = 'identite' | 'parcours' | 'competences' | 'documents'

const TAB_SECTIONS: Partial<Record<Tab, ListSectionKey[]>> = {
  parcours: ['experiences', 'education', 'certifications', 'projects'],
  competences: ['skills', 'languages'],
}

const SECTION_LABELS: Record<Section, string> = {
  identity: 'Identité',
  preferences: 'Recherche',
  education: 'Formations',
  certifications: 'Certifications',
  experiences: 'Expériences',
  projects: 'Projets',
  skills: 'Compétences',
  languages: 'Langues',
}

/** Profil en quatre rubriques. L'enregistrement reste sous les yeux, et on ne quitte pas la page sans prévenir. */
@Component({
  selector: 'app-profile-page',
  host: { '(window:beforeunload)': 'warnBeforeUnload($event)' },
  imports: [FieldEditor, ListSection, DatePipe, NgTemplateOutlet],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './profile-page.html',
})
export class ProfilePage {
  private readonly api = inject(ProfileApi)

  protected readonly identityFields = IDENTITY_FIELDS
  protected readonly preferenceFields = PREFERENCE_FIELDS
  protected readonly listSpecs = LIST_SPECS
  protected readonly tabs: { id: Tab; label: string }[] = [
    { id: 'identite', label: 'Identité' },
    { id: 'parcours', label: 'Parcours' },
    { id: 'competences', label: 'Compétences' },
    { id: 'documents', label: 'Documents' },
  ]
  protected readonly tab = signal<Tab>('identite')
  protected readonly currentSections = computed(() => TAB_SECTIONS[this.tab()] ?? [])
  protected readonly sectionLabels = SECTION_LABELS
  protected readonly reviewSections: Section[] = ['identity', 'preferences', ...LIST_SECTIONS]

  protected readonly profile = signal<ProfileData>(emptyProfile())
  protected readonly version = signal(0)
  protected readonly checks = signal<Check[]>([])
  protected readonly dirty = signal(false)
  protected readonly saving = signal(false)
  protected readonly loading = signal(true)
  protected readonly message = signal<{ kind: 'ok' | 'error'; text: string; conflict?: boolean } | null>(null)

  protected readonly sources = signal<ProfileDocument[]>([])
  protected readonly photos = signal<ProfileDocument[]>([])
  protected readonly questions = signal<Question[]>([])
  protected readonly uploading = signal<DocumentKind | null>(null)

  protected readonly review = signal<{ document: ProfileDocument; extraction: Extraction } | null>(null)

  protected readonly oldSources = computed(() => this.sources().filter((d) => !d.active))
  protected readonly oldPhotos = computed(() => this.photos().filter((d) => !d.active))
  protected readonly activePhoto = computed(() => this.photos().find((p) => p.active) ?? null)
  /** ACIP rédige seul missions, outils et titres : seuls les doutes sur ce qu'il a lu dans le document sont montrés. */
  protected readonly openQuestions = computed(() =>
    this.questions().filter((q) => q.status === 'OPEN' && /n'apparaît pas tel quel|document est long/.test(q.question)),
  )
  protected readonly todoCount = computed(() => this.checks().length + this.openQuestions().length)

  private poll: ReturnType<typeof setInterval> | null = null

  constructor() {
    inject(DestroyRef).onDestroy(() => this.stopPolling())
    void this.loadAll()
  }

  /** Appelée par le routeur avant de quitter la page. */
  canLeave(): boolean {
    return !this.dirty() || confirm('Tes modifications ne sont pas enregistrées. Quitter quand même ?')
  }

  protected warnBeforeUnload(event: BeforeUnloadEvent): void {
    if (this.dirty()) event.preventDefault()
  }

  // --- Chargement ---

  protected async loadAll(): Promise<void> {
    this.loading.set(true)
    try {
      const [profile] = await Promise.all([this.api.profile(), this.refreshDocuments(), this.refreshQuestions()])
      this.profile.set(profile.data)
      this.version.set(profile.version)
      this.checks.set(profile.checks)
      this.dirty.set(false)
      this.message.set(null)
    } catch (error) {
      this.fail(error)
    } finally {
      this.loading.set(false)
    }
  }

  private async refreshDocuments(): Promise<void> {
    const [sources, photos] = await Promise.all([this.api.documents('SOURCE'), this.api.documents('PHOTO')])
    this.sources.set(sources)
    this.photos.set(photos)
    if (sources.some((d) => d.extractionStatus === 'PENDING')) {
      this.startPolling()
    } else {
      this.stopPolling()
    }
  }

  private async refreshQuestions(): Promise<void> {
    this.questions.set(await this.api.questions())
  }

  private startPolling(): void {
    this.poll ??= setInterval(async () => {
      try {
        const before = this.sources().filter((d) => d.extractionStatus === 'PENDING').map((d) => d.id)
        await this.refreshDocuments()
        const finished = this.sources().find((d) => before.includes(d.id) && d.extractionStatus !== 'PENDING')
        if (finished) {
          await this.refreshQuestions()
          if (finished.extractionStatus === 'DONE') await this.openReview(finished)
        }
      } catch {
        // Le backend redémarre peut-être : on réessaiera au prochain passage.
      }
    }, POLL_MS)
  }

  private stopPolling(): void {
    if (this.poll) clearInterval(this.poll)
    this.poll = null
  }

  // --- Profil ---

  protected setSection(section: Section, value: unknown): void {
    this.profile.update((p) => ({ ...p, [section]: value }))
    this.dirty.set(true)
  }

  protected listItems(section: ListSectionKey): Record<string, unknown>[] {
    return this.profile()[section] as Record<string, unknown>[]
  }

  protected async save(): Promise<void> {
    this.saving.set(true)
    try {
      const saved = await this.api.save(this.profile(), this.version())
      this.profile.set(saved.data)
      this.version.set(saved.version)
      this.checks.set(saved.checks)
      this.dirty.set(false)
      this.message.set({ kind: 'ok', text: 'Profil enregistré.' })
    } catch (error) {
      const conflict = error instanceof HttpErrorResponse && error.status === 409
      this.message.set({ kind: 'error', text: errorMessage(error), conflict })
    } finally {
      this.saving.set(false)
    }
  }

  // --- Documents et photo ---

  protected async upload(kind: DocumentKind, event: Event): Promise<void> {
    const input = event.target as HTMLInputElement
    const file = input.files?.[0]
    input.value = ''
    if (!file) return
    this.uploading.set(kind)
    try {
      await this.api.upload(kind, file)
      await this.refreshDocuments()
      this.message.set({
        kind: 'ok',
        text: kind === 'SOURCE'
          ? 'Document reçu. Sa lecture prend quelques minutes.'
          : 'Photo enregistrée.',
      })
    } catch (error) {
      this.fail(error)
    } finally {
      this.uploading.set(null)
    }
  }

  protected async activate(document: ProfileDocument): Promise<void> {
    try {
      await this.api.activate(document.id)
      await this.refreshDocuments()
    } catch (error) {
      this.fail(error)
    }
  }

  protected async remove(document: ProfileDocument): Promise<void> {
    const what = document.kind === 'PHOTO' ? 'cette photo' : 'ce document et ce qui en a été extrait'
    if (!confirm(`Supprimer définitivement ${what} (version ${document.version}) ? Ton profil enregistré ne change pas.`)) {
      return
    }
    try {
      await this.api.delete(document.id)
      if (this.review()?.document.id === document.id) this.review.set(null)
      await Promise.all([this.refreshDocuments(), this.refreshQuestions()])
    } catch (error) {
      this.fail(error)
    }
  }

  protected fileUrl(document: ProfileDocument): string {
    return this.api.fileUrl(document.id)
  }

  protected size(bytes: number): string {
    return bytes < 1024 * 1024 ? `${Math.max(1, Math.round(bytes / 1024))} Ko` : `${(bytes / 1024 / 1024).toFixed(1)} Mo`
  }

  // --- Relecture de l'extraction ---

  protected async openReview(document: ProfileDocument): Promise<void> {
    try {
      this.review.set({ document, extraction: await this.api.extraction(document.id) })
      // Le panneau s'affiche en haut de la colonne principale, souvent hors de l'écran : on l'amène sous les yeux.
      setTimeout(() => globalThis.document?.getElementById('review')?.scrollIntoView({ behavior: 'smooth', block: 'start' }))
    } catch (error) {
      this.fail(error)
    }
  }

  protected sectionLabel(section: string): string {
    return SECTION_LABELS[section as Section] ?? section
  }

  protected draftCount(section: Section): number {
    const draft = this.review()?.extraction.draft
    if (!draft) return 0
    const value = draft[section]
    return Array.isArray(value)
      ? value.length
      : Object.values(value as object).filter((v) => v !== null && v !== '' && !(Array.isArray(v) && v.length === 0)).length
  }

  protected take(section: Section | 'all'): void {
    const draft = this.review()?.extraction.draft
    if (!draft) return
    const [next, report] = section === 'all' ? mergeAll(this.profile(), draft) : mergeSection(this.profile(), draft, section)
    this.profile.set(next)
    this.dirty.set(true)
    this.message.set({
      kind: 'ok',
      text: `${report.added} élément(s) ajouté(s), ${report.filled} champ(s) rempli(s). Relis, puis enregistre.`,
    })
  }

  // --- À compléter ---

  protected async setQuestion(question: Question, status: Question['status']): Promise<void> {
    try {
      await this.api.updateQuestion(question.id, status)
      await this.refreshQuestions()
    } catch (error) {
      this.fail(error)
    }
  }

  private fail(error: unknown): void {
    this.message.set({ kind: 'error', text: errorMessage(error) })
  }
}
