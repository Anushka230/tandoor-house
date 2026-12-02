import { effect, signal } from '@angular/core';
import { Api } from './api';

/**
 * Reactive data loader for a page. `fn` is re-run whenever a signal it reads synchronously changes (the date range, a page number,
 * the live-data tick) and the latest request wins, so a slow answer can never overwrite a newer one. Call from a field initialiser.
 */
export function query<T>(fn: () => Promise<T>) {
  const data = signal<T | null>(null), loading = signal(true), error = signal('');
  let seq = 0;
  const run = () => {
    const my = ++seq; loading.set(true);
    fn().then(v => { if (my === seq) { data.set(v); error.set(''); loading.set(false); } },
      e => { if (my === seq) { error.set(Api.message(e, 'Could not load this data.')); loading.set(false); } });
  };
  effect(() => run());
  return { data, loading, error, reload: run };
}
