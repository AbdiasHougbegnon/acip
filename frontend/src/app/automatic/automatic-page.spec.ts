import { provideHttpClient } from '@angular/common/http'
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing'
import { TestBed } from '@angular/core/testing'
import { provideRouter } from '@angular/router'

import type { AutoRule } from '../core/auto-rules-api'
import { AutomaticPage } from './automatic-page'

const rule: AutoRule = {
  id: 'r1', name: 'Par défaut', isDefault: true, enabled: true, startsOn: null, endsOn: null,
  contracts: ['STAGE', 'ALTERNANCE'], cac40: true, allCompanies: false, companies: [],
}

describe('AutomaticPage', () => {
  it('combine les contrats et enregistre chaque clic', async () => {
    await TestBed.configureTestingModule({
      imports: [AutomaticPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents()
    const fixture = TestBed.createComponent(AutomaticPage)
    const http = TestBed.inject(HttpTestingController)
    http.expectOne('/api/v1/auto-rules').flush({ rules: [rule], active: ['r1'], matching: 4, remaining: 2 })
    await fixture.whenStable()
    fixture.detectChanges()
    const page = fixture.nativeElement as HTMLElement
    expect(page.textContent).toContain("4 aujourd'hui, dont 2 sans CV")
    const button = [...page.querySelectorAll('button')].find((b) => b.textContent?.startsWith('CDI'))!
    expect(button.getAttribute('aria-pressed')).toBe('false')
    button.click()
    const save = http.expectOne('/api/v1/auto-rules/r1')
    expect(save.request.method).toBe('PUT')
    expect((save.request.body as AutoRule).contracts).toEqual(['STAGE', 'ALTERNANCE', 'CDI'])
    fixture.destroy()
  })
})
