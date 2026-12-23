import { provideHttpClient } from '@angular/common/http'
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing'
import { TestBed } from '@angular/core/testing'

import { emptyProfile } from '../core/types'
import { ProfilePage } from './profile-page'

describe('ProfilePage', () => {
  it('garde « Enregistrer » visible dès une modification et prévient avant de quitter', async () => {
    await TestBed.configureTestingModule({ imports: [ProfilePage], providers: [provideHttpClient(), provideHttpClientTesting()] }).compileComponents()
    const fixture = TestBed.createComponent(ProfilePage)
    const http = TestBed.inject(HttpTestingController)
    http.expectOne('/api/v1/profile').flush({ data: emptyProfile(), version: 1, checks: [] })
    http.expectOne('/api/v1/profile/questions').flush([
      { id: 'q1', documentId: null, question: 'Quelles sont les missions effectuées chez Exemple SA ?', status: 'OPEN' },
    ])
    for (const pending of http.match(() => true)) pending.flush([])
    await fixture.whenStable()
    fixture.detectChanges()
    const page = fixture.nativeElement as HTMLElement
    expect(page.querySelector('.savebar')).toBeNull()
    expect(page.textContent).not.toContain('missions effectuées')
    expect(fixture.componentInstance.canLeave()).toBe(true)
    const name = page.querySelector<HTMLInputElement>('input[aria-label="Prénom"]')!
    name.value = 'Camille'
    name.dispatchEvent(new Event('input'))
    fixture.detectChanges()
    expect(page.querySelector('.savebar')?.textContent).toContain('Enregistrer')
    const ask = vi.spyOn(globalThis, 'confirm').mockReturnValue(false)
    expect(fixture.componentInstance.canLeave()).toBe(false)
    ask.mockRestore()
    fixture.destroy()
  })
})
