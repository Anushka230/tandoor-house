import { HttpClient } from '@angular/common/http';
import { Injectable, effect, inject } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { Api } from './api';
import { Auth } from './auth';
import { Meta } from './models';
import { Store } from './store';
import { Toasts } from '../shared/toast';

/**
 * Loads the data bounds ("meta") and keeps the dashboard fresh: a Server-Sent Events stream tells the browser when an import or a live POS
 * delivery changes the numbers, and every page reloads its own server-side aggregates. Nothing is bundled with the app.
 */
@Injectable({ providedIn: 'root' })
export class DataService {
  private http = inject(HttpClient);
  private store = inject(Store);
  private auth = inject(Auth);
  private api = inject(Api);
  private toasts = inject(Toasts);
  private abort?: AbortController;
  private retry = 0;
  private timer?: ReturnType<typeof setTimeout>;

  constructor() {
    effect(() => { if (this.auth.loggedIn()) { void this.loadMeta(); this.connect(); } else this.disconnect(); });
    document.addEventListener('visibilitychange', () => { if (!document.hidden && this.auth.loggedIn()) void this.loadMeta().then(() => this.store.dataTick.update(n => n + 1)); });
  }

  /** Runs before the app starts: runtime config (apiBase) only. */
  async init(): Promise<void> {
    try {
      const cfg = await firstValueFrom(this.http.get<{ apiBase?: string }>('config.json'));
      this.store.apiBase.set((cfg.apiBase ?? '').replace(/\/$/, ''));
    } catch { /* same origin */ }
  }

  async loadMeta(): Promise<void> {
    try { this.store.meta.set(await this.api.get<Meta>('/api/meta')); } catch { /* the page shows its own error */ }
  }

  private disconnect() { this.abort?.abort(); this.abort = undefined; this.store.live.set(false); }

  /** fetch()-based SSE reader (EventSource cannot send the Authorization header). Reconnects with back-off. */
  private connect() {
    if (this.abort) return;
    const ctl = this.abort = new AbortController();
    void (async () => {
      while (!ctl.signal.aborted) {
        try {
          const res = await fetch(this.api.endpoint('/api/events'), { headers: { Authorization: `Bearer ${this.auth.token()}`, Accept: 'text/event-stream' }, signal: ctl.signal });
          if (res.status === 401) { this.auth.logout(); return; }
          if (!res.ok || !res.body) throw new Error('stream unavailable');
          this.store.live.set(true); this.retry = 0;
          const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
          let buf = '';
          for (;;) {
            const { value, done } = await reader.read();
            if (done) break;
            buf += value; let i: number;
            while ((i = buf.indexOf('\n\n')) >= 0) { this.handle(buf.slice(0, i)); buf = buf.slice(i + 2); }
          }
        } catch { /* reconnect below */ }
        this.store.live.set(false);
        if (ctl.signal.aborted) return;
        await new Promise(r => setTimeout(r, Math.min(30000, 1500 * 2 ** Math.min(this.retry++, 5))));
      }
    })();
  }

  private handle(block: string) {
    const ev = /^event:\s*(.+)$/m.exec(block)?.[1];
    if (ev === 'data-changed') {
      clearTimeout(this.timer);
      this.timer = setTimeout(() => { void this.loadMeta().then(() => this.store.dataTick.update(n => n + 1)); this.toasts.info('Dashboard updated with new data'); }, 600);
    } else if (ev === 'import-updated') this.store.importTick.update(n => n + 1);
  }
}
