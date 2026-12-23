import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core'
import { RouterLink } from '@angular/router'

import { AutoRulesApi, type AutoRule, type AutoRules } from '../core/auto-rules-api'
import type { ContractKind } from '../core/contracts'
import { errorMessage } from '../core/profile-api'

const CHOICES: { id: ContractKind; label: string }[] = [
  { id: 'STAGE', label: 'Stage' },
  { id: 'ALTERNANCE', label: 'Alternance' },
  { id: 'CDI', label: 'CDI' },
  { id: 'CDD', label: 'CDD' },
]

/** Génération automatique : contrats, entreprises et périodes. Chaque changement est enregistré aussitôt. */
@Component({
  selector: 'app-automatic-page',
  imports: [RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (message(); as m) { <div class="notice toast" [class.error]="m.kind === 'error'" role="status"><span class="grow">{{ m.text }}</span><button type="button" class="link" (click)="message.set(null)">Fermer</button></div> }
    @if (data(); as d) {
      <div class="stack">
        <div>
          @if (d.active.length) {
            <p>ACIP prépare seul le CV des offres qui correspondent : <b>{{ d.matching }}</b> aujourd'hui, dont <b>{{ d.remaining }}</b> sans CV.</p>
          } @else {
            <p><b>Aucune règle active :</b> ACIP ne prépare aucun CV tout seul.</p>
          }
          <p class="muted small">Pour les autres offres, tu décides une par une dans <a routerLink="/offres">Offres</a>. Rien n'est envoyé sans ton accord.</p>
        </div>
        @for (r of d.rules; track r.id) {
          <section class="card">
            <div class="row-flex">
              <h2 class="grow">{{ r.isDefault ? 'Toute l’année' : r.name }} @if (d.active.includes(r.id)) { <span class="pill ok">en cours</span> }</h2>
              <label class="field check"><input type="checkbox" [checked]="r.enabled" [attr.aria-label]="'Activer : ' + r.name" (change)="change(r, { enabled: $any($event.target).checked })" /> Activée</label>
            </div>
            @if (r.isDefault) { @if (d.rules.length > 1) { <p class="small muted">S'applique quand aucune période n'est en cours.</p> } } @else {
              <div class="field-grid">
                <label class="field">Nom<input type="text" [value]="r.name" (change)="change(r, { name: $any($event.target).value })" /></label>
                <label class="field">Du<input type="date" [value]="r.startsOn ?? ''" (change)="change(r, { startsOn: $any($event.target).value || null })" /></label>
                <label class="field">Au (inclus)<input type="date" [value]="r.endsOn ?? ''" (change)="change(r, { endsOn: $any($event.target).value || null })" /></label>
              </div>
            }
            <h3>Contrats</h3>
            <div class="chips-row">
              @for (c of choices; track c.id) {
                <button type="button" [class.on]="r.contracts.includes(c.id)" [attr.aria-pressed]="r.contracts.includes(c.id)" (click)="toggleContract(r, c.id)">{{ c.label }}</button>
              }
            </div>
            @if (r.contracts.includes('CDI')) { <p class="small muted" style="margin-top: 6px">CDI comprend les annonces qui ne précisent pas le contrat.</p> }
            <h3>Entreprises</h3>
            <div class="chips-row">
              <button type="button" [class.on]="!r.allCompanies" [attr.aria-pressed]="!r.allCompanies" (click)="change(r, { allCompanies: false })">CAC 40 ou ma sélection</button>
              <button type="button" [class.on]="r.allCompanies" [attr.aria-pressed]="r.allCompanies" (click)="change(r, { allCompanies: true })">Toutes les entreprises</button>
            </div>
            @if (!r.allCompanies) {
              <label class="field check" style="margin-top: 10px"><input type="checkbox" [checked]="r.cac40" (change)="change(r, { cac40: $any($event.target).checked })" /> CAC 40</label>
              <details class="more" [open]="r.companies.length > 0"><summary>Ajouter d'autres entreprises</summary>
                <label class="field">Une par ligne, comme dans les annonces
                  <textarea rows="4" [value]="r.companies.join('\\n')" (change)="change(r, { companies: lines($any($event.target).value) })"></textarea></label>
              </details>
              @if (!r.companies.length) { <p class="small muted">Si tu ne précises rien, ACIP suit le CAC 40.</p> }
            }
            @if (!r.isDefault) { <button type="button" class="link danger" (click)="remove(r)">Supprimer cette période</button> }
          </section>
        }
        <div><button type="button" [disabled]="busy()" (click)="add(d)">Ajouter une période</button>
          <span class="small muted"> Pendant ses dates, elle remplace la règle de l'année.</span></div>
      </div>
    }
  `,
})
export class AutomaticPage {
  private readonly api = inject(AutoRulesApi)
  protected readonly choices = CHOICES
  protected readonly data = signal<AutoRules | null>(null)
  protected readonly busy = signal(false)
  protected readonly message = signal<{ kind: 'info' | 'error'; text: string } | null>(null)

  constructor() {
    void this.load()
  }

  private async load(): Promise<void> {
    try {
      this.data.set(await this.api.overview())
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
    }
  }

  protected activeNames(d: AutoRules): string {
    return d.rules.filter((r) => d.active.includes(r.id)).map((r) => `« ${r.name} »`).join(' et ')
  }

  protected lines(text: string): string[] {
    return text.split('\n').map((l) => l.trim()).filter(Boolean)
  }

  protected toggleContract(r: AutoRule, id: ContractKind): Promise<void> {
    return this.change(r, { contracts: r.contracts.includes(id) ? r.contracts.filter((c) => c !== id) : [...r.contracts, id] })
  }

  protected change(r: AutoRule, change: Partial<AutoRule>): Promise<void> {
    return this.run(() => this.api.save({ ...r, ...change }), 'Enregistré.')
  }

  /** Une période part des choix de la règle par défaut, pour trois mois à compter d'aujourd'hui. */
  protected add(d: AutoRules): Promise<void> {
    const base = d.rules.find((r) => r.isDefault)
    const day = (months: number) => {
      const date = new Date()
      date.setMonth(date.getMonth() + months)
      return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`
    }
    return this.run(
      () =>
        this.api.add({
          name: 'Nouvelle période',
          isDefault: false,
          enabled: false,
          startsOn: day(0),
          endsOn: day(3),
          contracts: base?.contracts ?? ['STAGE'],
          cac40: base?.cac40 ?? true,
          allCompanies: base?.allCompanies ?? false,
          companies: base?.companies ?? [],
        }),
      'Période ajoutée, pas encore active : règle-la, puis coche « Activée ».',
    )
  }

  protected async remove(r: AutoRule): Promise<void> {
    if (!confirm(`Supprimer la période « ${r.name} » ?`)) return
    await this.run(() => this.api.delete(r.id), 'Période supprimée.')
  }

  private async run(action: () => Promise<unknown>, text: string): Promise<void> {
    this.busy.set(true)
    try {
      await action()
      this.message.set({ kind: 'info', text })
    } catch (error) {
      this.message.set({ kind: 'error', text: errorMessage(error) })
      // Une case refusée par le serveur doit revenir à sa vraie valeur : l'écran est redessiné depuis la base.
      this.data.set(null)
    } finally {
      await this.load()
      this.busy.set(false)
    }
  }
}
