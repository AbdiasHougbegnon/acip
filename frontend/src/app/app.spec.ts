import { provideHttpClient } from '@angular/common/http'
import { provideHttpClientTesting } from '@angular/common/http/testing'
import { TestBed } from '@angular/core/testing'
import { provideRouter } from '@angular/router'
import { App } from './app'

describe('App', () => {
  it('affiche la navigation', async () => {
    await TestBed.configureTestingModule({ imports: [App], providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] }).compileComponents()
    const fixture = TestBed.createComponent(App)
    await fixture.whenStable()
    expect((fixture.nativeElement as HTMLElement).querySelector('.brand')?.textContent).toBe('ACIP')
  })
})
