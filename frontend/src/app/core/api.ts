import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { Store } from './store';

/** Thin typed wrapper over the REST API (the auth interceptor adds the token). */
@Injectable({ providedIn: 'root' })
export class Api {
  private http = inject(HttpClient);
  private store = inject(Store);
  private url(p: string) { return `${this.store.apiBase()}${p}`; }

  get<T>(p: string, params?: Record<string, string | number | undefined | null>) {
    let hp = new HttpParams();
    for (const [k, v] of Object.entries(params ?? {})) if (v !== undefined && v !== null && v !== '') hp = hp.set(k, String(v));
    return firstValueFrom(this.http.get<T>(this.url(p), { params: hp }));
  }
  post<T>(p: string, body: unknown = {}) { return firstValueFrom(this.http.post<T>(this.url(p), body)); }
  /** Raw client for streaming uploads with progress events. */
  get client() { return this.http; }
  endpoint(p: string) { return this.url(p); }

  /** The server's {message} when present, otherwise a generic text. */
  static message(e: unknown, fallback = 'Something went wrong. Please try again.'): string {
    const err = e as HttpErrorResponse;
    if (err?.status === 0) return 'Cannot reach the server. Check your connection and that the API is running.';
    return err?.error?.message || fallback;
  }
}
