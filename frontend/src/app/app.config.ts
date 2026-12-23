import { provideHttpClient, withInterceptors } from '@angular/common/http'
import { type ApplicationConfig, LOCALE_ID, provideBrowserGlobalErrorListeners } from '@angular/core'
import { registerLocaleData } from '@angular/common'
import localeFr from '@angular/common/locales/fr'
import { provideRouter, withComponentInputBinding } from '@angular/router'

import { routes } from './app.routes'
import { connectionInterceptor } from './core/connection'
import { clientHeaderInterceptor } from './core/profile-api'

registerLocaleData(localeFr)

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideRouter(routes, withComponentInputBinding()),
    provideHttpClient(withInterceptors([clientHeaderInterceptor, connectionInterceptor])),
    { provide: LOCALE_ID, useValue: 'fr' },
  ],
}
