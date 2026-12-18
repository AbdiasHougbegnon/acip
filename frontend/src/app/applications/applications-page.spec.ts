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
  cvVersion: 1,
  atsPassed: 9,
  atsApplicable: 10,
  fit: 72,
  priority: 'HAUTE',
  submissionState: null,
  submissionReport: null,
}

describe('ApplicationsPage', () => {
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

    ;(page.querySelector('tbody tr') as HTMLElement).click()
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
