import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core'

import { CONTRACT_FILTERS, matchesContract, type ContractKind } from './contracts'

/** Filtre par contrat. CDI et CDD n'apparaissent qu'une fois « Emplois » choisi. */
@Component({
  selector: 'app-contract-filter',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="chips-row" role="group" aria-label="Filtrer par contrat">
      @for (f of shown(); track f.id) {
        <button type="button" [class.on]="(value() ?? '') === f.id" [attr.aria-pressed]="(value() ?? '') === f.id" (click)="valueChange.emit(f.id)">{{ f.label }} <small>{{ count(f.id) }}</small></button>
      }
    </div>
  `,
})
export class ContractFilter {
  readonly value = input<string>()
  readonly contracts = input.required<ContractKind[]>()
  readonly valueChange = output<string>()
  protected readonly shown = computed(() => {
    const jobs = ['EMPLOI', 'CDI', 'CDD'].includes(this.value() ?? '')
    return CONTRACT_FILTERS.filter((f) => jobs || (f.id !== 'CDI' && f.id !== 'CDD'))
  })

  protected count(filter: string): number {
    return this.contracts().filter((c) => matchesContract(c, filter)).length
  }
}
