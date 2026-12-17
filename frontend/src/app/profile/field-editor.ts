import { ChangeDetectionStrategy, Component, input, output } from '@angular/core'

import type { FieldSpec } from '../core/fields'

type Value = Record<string, unknown>

/** Édite un objet du profil (identité, une expérience, une formation…) à partir de la liste de ses champs. */
@Component({
  selector: 'app-field-editor',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="field-grid">
      @for (field of fields(); track field.key) {
        <label class="field" [class.wide]="field.wide || field.type === 'textarea' || field.type === 'lines'"
               [class.check]="field.type === 'checkbox'">
          <span class="field-label">
            {{ field.label }}
            @if (field.locked) {
              <span class="lock" title="Fait verrouillé : repris tel quel dans tes CV, jamais réécrit par un agent">verrouillé</span>
            }
          </span>
          @switch (field.type) {
            @case ('select') {
              <select [attr.aria-label]="field.label" [value]="text(field)" (change)="set(field, $any($event.target).value || null)">
                <option value="">—</option>
                @for (option of field.options; track option.value) {
                  <option [value]="option.value" [selected]="option.value === value()[field.key]">{{ option.label }}</option>
                }
              </select>
            }
            @case ('textarea') {
              <textarea [attr.aria-label]="field.label" rows="3" [value]="text(field)" (input)="set(field, $any($event.target).value)"></textarea>
            }
            @case ('lines') {
              <textarea [attr.aria-label]="field.label" rows="4" [value]="lines(field)" (input)="setLines(field, $any($event.target).value)"></textarea>
            }
            @case ('tags') {
              <input [attr.aria-label]="field.label" type="text" [value]="tags(field)" (change)="setTags(field, $any($event.target).value)" />
            }
            @case ('checkbox') {
              <input [attr.aria-label]="field.label" type="checkbox" [checked]="!!value()[field.key]" (change)="set(field, $any($event.target).checked)" />
            }
            @case ('month') {
              <input [attr.aria-label]="field.label" type="month" [value]="text(field)" (change)="set(field, $any($event.target).value || null)" />
            }
            @case ('number') {
              <input [attr.aria-label]="field.label" type="number" min="0" [value]="text(field)"
                     (change)="set(field, $any($event.target).value === '' ? null : +$any($event.target).value)" />
            }
            @default {
              <input [attr.aria-label]="field.label" type="text" [value]="text(field)" (input)="set(field, $any($event.target).value)" />
            }
          }
        </label>
      }
    </div>
  `,
})
export class FieldEditor {
  readonly fields = input.required<FieldSpec[]>()
  readonly value = input.required<Value>()
  readonly valueChange = output<Value>()

  protected text(field: FieldSpec): string {
    const v = this.value()[field.key]
    return v === null || v === undefined ? '' : String(v)
  }

  protected lines(field: FieldSpec): string {
    return ((this.value()[field.key] as string[] | undefined) ?? []).join('\n')
  }

  protected tags(field: FieldSpec): string {
    return ((this.value()[field.key] as string[] | undefined) ?? []).join(', ')
  }

  protected set(field: FieldSpec, raw: unknown): void {
    const v = typeof raw === 'string' && raw.trim() === '' ? null : raw
    this.valueChange.emit({ ...this.value(), [field.key]: v })
  }

  protected setLines(field: FieldSpec, raw: string): void {
    this.set(field, raw.split('\n').map((l) => l.trim()).filter(Boolean))
  }

  protected setTags(field: FieldSpec, raw: string): void {
    this.set(field, raw.split(',').map((t) => t.trim()).filter(Boolean))
  }
}
