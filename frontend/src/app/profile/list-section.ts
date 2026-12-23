import { ChangeDetectionStrategy, Component, input, output } from '@angular/core'

import type { ListSpec } from '../core/fields'
import type { Origin } from '../core/types'
import { FieldEditor } from './field-editor'

type Item = Record<string, unknown>

/** Une section en liste du profil : expériences, formations, compétences… avec ajout et suppression. */
@Component({
  selector: 'app-list-section',
  imports: [FieldEditor],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="items">
      @for (item of items(); track $index; let i = $index) {
        <details class="item" [open]="!item['id']">
          <summary>
            <span class="item-title">{{ spec().itemLabel(item) }}</span>
            @if (fromAgent(item)) { <span class="pill warn">ajouté par ACIP</span> }
          </summary>
          <div class="item-body">
            <app-field-editor [fields]="spec().fields" [value]="item" (valueChange)="update(i, $event)" />
            <button type="button" class="link danger" (click)="remove(i)">Supprimer</button>
          </div>
        </details>
      } @empty {
        <p class="muted">Rien pour l'instant.</p>
      }
    </div>
    <button type="button" (click)="add()">{{ spec().addLabel }}</button>
  `,
})
export class ListSection {
  readonly spec = input.required<ListSpec>()
  readonly items = input.required<Item[]>()
  readonly itemsChange = output<Item[]>()

  protected fromAgent(item: Item): boolean {
    return (item['origin'] as Origin | undefined)?.type === 'AGENT'
  }

  protected update(index: number, value: Item): void {
    this.itemsChange.emit(this.items().map((item, i) => (i === index ? value : item)))
  }

  protected remove(index: number): void {
    this.itemsChange.emit(this.items().filter((_, i) => i !== index))
  }

  protected add(): void {
    this.itemsChange.emit([...this.items(), { origin: { type: 'USER' } }])
  }
}
