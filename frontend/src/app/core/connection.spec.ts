import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http'
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing'
import { TestBed } from '@angular/core/testing'

import { connectionInterceptor, offline } from './connection'

describe('connectionInterceptor', () => {
  it('signale une panne du serveur, puis son retour, sans confondre avec un refus', () => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(withInterceptors([connectionInterceptor])), provideHttpClientTesting()] })
    const http = TestBed.inject(HttpClient)
    const server = TestBed.inject(HttpTestingController)
    const call = (status: number) => {
      http.get('/x').subscribe({ error: () => undefined })
      server.expectOne('/x').flush({}, { status, statusText: 'x' })
      return offline()
    }
    expect(call(500)).toBe(true)
    expect(call(200)).toBe(false)
    expect(call(404)).toBe(false)
  })
})
