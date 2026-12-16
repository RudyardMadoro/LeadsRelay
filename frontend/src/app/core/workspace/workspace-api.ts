import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { SessionService } from '../authentication/session.service';

export function errorMessage(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    if (error.status === 403) return 'Your workspace permissions do not allow this action.';
    if (error.status === 404) return 'This record is unavailable or you no longer have access.';
    if (error.error?.error?.message) return error.error.error.message;
    if (error.status === 409) return 'This record changed. Refresh it before trying again.';
  }
  return 'Request failed. Check your connection and refresh.';
}

@Injectable({providedIn: 'root'})
export class WorkspaceApi {
  private readonly http = inject(HttpClient);
  private readonly session = inject(SessionService);

  private url(path: string) {
    return '/api/workspaces/' + encodeURIComponent(this.session.workspaceId()) + '/' + path;
  }

  get<T>(path: string) {
    return this.http.get<T>(this.url(path));
  }

  post<T>(path: string, body: unknown, headers?: Record<string, string>) {
    return this.http.post<T>(this.url(path), body, {headers});
  }

  patch<T>(path: string, body: unknown) {
    return this.http.patch<T>(this.url(path), body);
  }

  put<T>(path: string, body: unknown) {
    return this.http.put<T>(this.url(path), body);
  }

  delete<T>(path: string, body?: unknown) {
    return this.http.delete<T>(this.url(path), {body});
  }
}
