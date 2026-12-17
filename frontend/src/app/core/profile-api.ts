import { HttpClient, HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http'
import { Injectable, inject } from '@angular/core'
import { firstValueFrom, type Observable } from 'rxjs'

import type { DocumentKind, Extraction, ProfileData, ProfileDocument, Question, VersionedProfile } from './types'

/**
 * Toute requête qui modifie quelque chose porte l'en-tête X-Requested-By : le backend refuse les autres.
 * Un site tiers ouvert dans le navigateur ne peut pas l'ajouter (protection CSRF).
 */
export const clientHeaderInterceptor: HttpInterceptorFn = (request, next) =>
  next(request.method === 'GET' ? request : request.clone({ setHeaders: { 'X-Requested-By': 'acip' } }))

/** Message lisible à partir d'une erreur HTTP (corps problem+json du backend). */
export function errorMessage(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    const problem = error.error as { detail?: string; title?: string } | null
    if (error.status === 0) return 'Le backend ne répond pas : est-il démarré ?'
    return problem?.detail ?? problem?.title ?? `Erreur ${error.status}`
  }
  return error instanceof Error ? error.message : String(error)
}

@Injectable({ providedIn: 'root' })
export class ProfileApi {
  private readonly http = inject(HttpClient)
  private readonly base = '/api/v1/profile'

  profile(): Promise<VersionedProfile> {
    return this.call(this.http.get<VersionedProfile>(this.base))
  }

  save(data: ProfileData, version: number): Promise<VersionedProfile> {
    return this.call(this.http.put<VersionedProfile>(this.base, { data, version }))
  }

  documents(kind: DocumentKind): Promise<ProfileDocument[]> {
    return this.call(this.http.get<ProfileDocument[]>(`${this.base}/documents`, { params: { kind } }))
  }

  upload(kind: DocumentKind, file: File): Promise<ProfileDocument> {
    const form = new FormData()
    form.append('kind', kind)
    form.append('file', file)
    return this.call(this.http.post<ProfileDocument>(`${this.base}/documents`, form))
  }

  activate(id: string): Promise<ProfileDocument> {
    return this.call(this.http.post<ProfileDocument>(`${this.base}/documents/${id}/activate`, null))
  }

  delete(id: string): Promise<void> {
    return this.call(this.http.delete<void>(`${this.base}/documents/${id}`))
  }

  extraction(id: string): Promise<Extraction> {
    return this.call(this.http.get<Extraction>(`${this.base}/documents/${id}/extraction`))
  }

  fileUrl(id: string): string {
    return `${this.base}/documents/${id}/file`
  }

  questions(): Promise<Question[]> {
    return this.call(this.http.get<Question[]>(`${this.base}/questions`))
  }

  updateQuestion(id: string, status: Question['status']): Promise<void> {
    return this.call(this.http.patch<void>(`${this.base}/questions/${id}`, { status }))
  }

  private call<T>(request: Observable<T>): Promise<T> {
    return firstValueFrom(request)
  }
}
