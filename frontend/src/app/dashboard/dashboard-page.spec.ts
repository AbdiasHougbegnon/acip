import { provideHttpClient } from '@angular/common/http'
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing'
import { TestBed } from '@angular/core/testing'
import { provideRouter } from '@angular/router'

import { DashboardPage } from './dashboard-page'

describe('DashboardPage', () => {
  it("montre d'abord les dossiers qui attendent, avec un lien direct", async () => {
    await TestBed.configureTestingModule({
      imports: [DashboardPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents()
    const fixture = TestBed.createComponent(DashboardPage)
    const http = TestBed.inject(HttpTestingController)
    http.expectOne('/api/v1/dashboard').flush({ internships: 10, jobs: 1, inProgress: 0 })
    http.expectOne('/api/v1/applications').flush([
      { id: 'a1', offerTitle: 'Analyste', offerCompany: 'Exemple SA', contract: 'STAGE', status: 'PENDING_APPROVAL' },
      { id: 'a2', offerTitle: 'Déjà envoyée', offerCompany: 'Exemple SA', contract: 'CDI', status: 'SUBMITTED' },
    ])
    await fixture.whenStable()
    fixture.detectChanges()
    const page = fixture.nativeElement as HTMLElement
    expect(page.querySelector('h1')?.textContent).toBe("1 dossier t'attend")
    expect(page.querySelector('.row')?.getAttribute('href')).toContain('dossier=a1')
    expect(page.textContent).not.toContain('Déjà envoyée')
    expect(page.textContent).toContain('10 stages')
    fixture.destroy()
  })
})
