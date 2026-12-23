import { HttpErrorResponse, HttpResponse, type HttpInterceptorFn } from '@angular/common/http'
import { signal } from '@angular/core'
import { finalize, tap } from 'rxjs'

/** Au-delà, une lecture sans réponse signifie que le serveur ou sa base est arrêté. */
const SLOW_MS = 8000

/** Vrai quand ACIP ne répond plus : le cadre de l'appli l'explique, au lieu de laisser une page vide. */
export const offline = signal(false)

/** Seules les lectures comptent : une action (collecte, lecture d'une annonce) peut légitimement être longue. */
export const connectionInterceptor: HttpInterceptorFn = (request, next) => {
  if (request.method !== 'GET') return next(request)
  const timer = setTimeout(() => offline.set(true), SLOW_MS)
  return next(request).pipe(
    tap({
      next: (event) => {
        if (event instanceof HttpResponse) offline.set(false)
      },
      error: (error: unknown) => {
        if (error instanceof HttpErrorResponse) offline.set(error.status === 0 || error.status >= 500)
      },
    }),
    finalize(() => clearTimeout(timer)),
  )
}
