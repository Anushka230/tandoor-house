import { Injectable, computed, signal } from '@angular/core';
import { Meta } from './models';
import { addDays, ymd } from './fmt';

export type Preset = 'today' | 'yesterday' | '7d' | '30d' | '90d' | 'year' | 'all' | 'custom';
export const PRESETS: [Preset, string][] = [['today', 'Today'], ['yesterday', 'Yesterday'], ['7d', 'Last 7 days'], ['30d', 'Last 30 days'], ['90d', 'Last 90 days'], ['year', 'This year'], ['all', 'All time'], ['custom', 'Custom']];

/** Global dashboard state: the selected date range (shared by every page), data bounds, live-update tick and theme. */
@Injectable({ providedIn: 'root' })
export class Store {
  readonly apiBase = signal('');
  readonly meta = signal<Meta | null>(null);
  readonly preset = signal<Preset>('all');
  readonly customFrom = signal('');
  readonly customTo = signal('');
  readonly theme = signal<'light' | 'dark'>((localStorage.getItem('th-theme') as 'light' | 'dark') || 'light');
  readonly live = signal(false);
  /** Bumped when the server reports new data; pages reload on it. */
  readonly dataTick = signal(0);
  readonly importTick = signal(0);

  readonly today = computed(() => this.meta()?.today ?? ymd(new Date()));
  /** {from, to} as yyyy-MM-dd, or empty strings for all time. */
  readonly range = computed<{ from: string; to: string }>(() => {
    const t = this.today(); const p = this.preset();
    switch (p) {
      case 'today': return { from: t, to: t };
      case 'yesterday': { const y = addDays(t, -1); return { from: y, to: y }; }
      case '7d': return { from: addDays(t, -6), to: t };
      case '30d': return { from: addDays(t, -29), to: t };
      case '90d': return { from: addDays(t, -89), to: t };
      case 'year': return { from: t.slice(0, 4) + '-01-01', to: t };
      case 'custom': { let f = this.customFrom(), e = this.customTo(); if (f && e && f > e) [f, e] = [e, f]; return { from: f, to: e }; }
      default: return { from: '', to: '' };
    }
  });
  readonly label = computed(() => { const r = this.range(); return r.from ? (r.from === r.to ? r.from : `${r.from} → ${r.to}`) : 'All time'; });

  /** Query-string params for the API (all time = no date params). */
  params(extra: Record<string, string | number | undefined> = {}): Record<string, string | number | undefined> {
    const r = this.range();
    return { ...(r.from ? { from: r.from } : {}), ...(r.to ? { to: r.to } : {}), ...extra };
  }

  setCustom(from: string, to: string) { this.customFrom.set(from); this.customTo.set(to); this.preset.set('custom'); }
  toggleTheme() { const t = this.theme() === 'dark' ? 'light' : 'dark'; this.theme.set(t); localStorage.setItem('th-theme', t); }
  reset() { this.meta.set(null); this.live.set(false); }
}
