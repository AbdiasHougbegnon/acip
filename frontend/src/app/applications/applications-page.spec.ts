import { provideHttpClient } from '@angular/common/http'
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing'
import { TestBed } from '@angular/core/testing'
import { provideRouter } from '@angular/router'

import type { Application } from '../core/applications-api'
import { ApplicationsPage } from './applications-page'

const pending: Application = {
  id: 'a1',
  offerId: 'o1',
  cvVersionId: 'v1',
  status: 'PENDING_APPROVAL',
  approvalDeadline: new Date(Date.now() + 35 * 60_000).toISOString(),
  reminderSentAt: null,
  decidedAt: null,
  decisionNote: null,
  submittedAt: null,
  submissionChannel: null,
  submissionProof: null,
  outcome: null,
  createdAt: new Date().toISOString(),
  offerTitle: 'Administrateur systèmes',
  offerCompany: 'Exemple SA',
  offerUrl: 'https://exemple.org/offre',
  offerLocation: 'Paris',
  contract: 'STAGE',
  cvVersion: 1,
  atsPassed: 9,
  atsApplicable: 10,
  fit: 72,
  priority: 'HAUTE',
  submissionState: null,
  submissionReport: null,
}

describe('ApplicationsPage', () => {
  it('filtre par contrat et par statut, et cache les versions remplacées', async () => {
    await TestBed.configureTestingModule({
      imports: [ApplicationsPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents()
    const fixture = TestBed.createComponent(ApplicationsPage)
    fixture.componentRef.setInput('contrat', 'EMPLOI')
    fixture.componentRef.setInput('statut', 'A_VALIDER')
    TestBed.inject(HttpTestingController).expectOne('/api/v1/applications').flush([
      { ...pending, offerCompany: 'Stage SA', approvalDeadline: null },
      { ...pending, id: 'a2', offerId: 'o2', offerCompany: 'Permanent SA', contract: 'CDI', approvalDeadline: null },
      { ...pending, id: 'a3', offerId: 'o3', offerCompany: 'Envoyée SA', contract: 'CDI', status: 'SUBMITTED' },
      { ...pending, id: 'a4', offerId: 'o2', offerCompany: 'Ancienne SA', contract: 'CDI', status: 'EXPIRED', cvVersion: 0 },
    ])
    await fixture.whenStable()
    fixture.detectChanges()
    const rows = () => [...(fixture.nativeElement as HTMLElement).querySelectorAll('.split-list .row')].map((r) => r.textContent)
    expect(rows()).toHaveLength(1)
    expect(rows()[0]).toContain('Permanent SA')
    fixture.componentRef.setInput('contrat', undefined)
    fixture.componentRef.setInput('statut', 'TOUTES')
    await fixture.whenStable()
    fixture.detectChanges()
    expect(rows()).toHaveLength(3)
    expect(rows().join()).not.toContain('Ancienne SA')
    fixture.destroy()
  })

  it('liste les candidatures avec le temps restant et approuve sur « Valider »', async () => {
    await TestBed.configureTestingModule({
      imports: [ApplicationsPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents()
    const fixture = TestBed.createComponent(ApplicationsPage)
    const http = TestBed.inject(HttpTestingController)
    http.expectOne('/api/v1/applications').flush([pending])
    await fixture.whenStable()
    fixture.detectChanges()
    const page = fixture.nativeElement as HTMLElement
    expect(page.textContent).toContain('Exemple SA')
    expect(page.textContent).toMatch(/3[45] min/)

    ;(page.querySelector('.split-list .row') as HTMLElement).click()
    fixture.detectChanges()
    http.expectOne('/api/v1/applications/a1/events').flush([])
    await fixture.whenStable()
    fixture.detectChanges()
    const validate = [...page.querySelectorAll('button')].find((b) => b.textContent?.trim() === 'Valider')!
    validate.click()
    const approve = http.expectOne('/api/v1/applications/a1/approve')
    expect(approve.request.method).toBe('POST')
    approve.flush({ ...pending, status: 'APPROVED', submissionState: 'QUEUED' })
    fixture.destroy()
  })
})
