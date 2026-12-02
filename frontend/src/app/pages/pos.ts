import { Component, inject } from '@angular/core';
import { DatePipe, NgClass } from '@angular/common';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { query } from '../core/query';
import { PosLog, PosStatus } from '../core/models';
import { num } from '../core/fmt';
import { Toasts } from '../shared/toast';
import { StateComponent } from '../shared/ui';

const STATE: Record<string, [string, string]> = {
  NOT_CONFIGURED: ['Not configured', 'qs-processing'], WAITING_FOR_FIRST_DELIVERY: ['Waiting for the first delivery', 'up-UPLOADED'], CONNECTED: ['Connected', 'ps-CONNECTED'], ERROR: ['Last delivery failed', 'ps-ERROR'],
};

@Component({
  selector: 'app-pos', imports: [DatePipe, NgClass, StateComponent],
  template: `
  <div class="note"><b>Honest status:</b> this synchronisation pipeline is built and tested with <b>simulated</b> deliveries only. It has <b>not</b> been tested against the real Tandoor House POS, and the data export alone does not reveal which integration the POS offers (database, API, or file export). See the checklist below.</div>
  <div class="grid">
    <div class="card c5">
      <div class="head"><div><h3>Connection</h3><div class="sub">POS → connector → this server → PostgreSQL → dashboard</div></div></div>
      <app-state [loading]="s.loading()" [error]="s.error()" [has]="!!s.data()" (retry)="s.reload()">
      @if (s.data(); as p) {
        <div class="chips"><span class="pill" [ngClass]="stateOf(p.state)[1]">{{ stateOf(p.state)[0] }}</span><span class="pill" [class.on]="p.webhookConfigured">Shared key {{ p.webhookConfigured ? 'set' : 'not set (POS_WEBHOOK_SECRET)' }}</span></div>
        <dl class="kvl">
          <dt>Last successful sync</dt><dd>{{ p.lastSuccessAt ? (p.lastSuccessAt | date: 'MMM d, y · h:mm a') : 'Never' }}</dd>
          <dt>Newest live order received</dt><dd>{{ p.lastOrderTs ? (p.lastOrderTs | date: 'MMM d, y · h:mm a') : '–' }}</dd>
          <dt>Resume point (order GID)</dt><dd>{{ p.lastOrderGid ?? '–' }}</dd>
          <dt>Connector</dt><dd>{{ p.connector || '–' }}</dd>
          <dt>Live orders stored</dt><dd>{{ n(p.liveOrders) }}</dd>
          <dt>Historical orders (workbook)</dt><dd>{{ n(p.historicalOrders) }}</dd>
          <dt>Failed deliveries</dt><dd [class.err]="p.failedCount > 0">{{ p.failedCount }} since the last success</dd>
        </dl>
        @if (p.lastError) { <div class="form-error">Last error: {{ p.lastError }}</div> }
      }
      </app-state>
    </div>
    <div class="card c7"><h3>How the connector delivers data</h3>
      <dl class="def">
        <dt>Endpoint</dt><dd><code>POST /api/pos/sync</code> with a JSON body of rows keyed by the POS column names, in five arrays: <code>items</code>, <code>orders</code>, <code>orderItems</code>, <code>paymentHeaders</code>, <code>paymentDetails</code>.</dd>
        <dt>Security</dt><dd><code>X-Pos-Signature: sha256=HMAC_SHA256(POS_WEBHOOK_SECRET, raw body)</code>; rate limited; over HTTPS in production.</dd>
        <dt>Duplicates &amp; retries</dt><dd>Every row is upserted by its POS GID, so a delivery can be repeated safely. Failed deliveries are logged with their payload and can be retried below.</dd>
        <dt>Incremental</dt><dd>The connector resumes after <b>Resume point</b>; the server records it after every successful delivery.</dd>
        <dt>Needed from the restaurant</dt><dd>Which database the Windows POS uses (the GIDs suggest SQL Server), read-only access to it for a connector on the same PC, and the POS vendor's confirmation. The <code>connector/</code> folder contains a ready simulator and sender.</dd>
      </dl></div>
  </div>

  <h2 class="section">Sync log</h2>
  <div class="card">
    <app-state [loading]="l.loading()" [error]="l.error()" [has]="!!l.data()" [empty]="!!l.data() && l.data()!.length === 0" emptyTitle="No deliveries yet" emptyText="Nothing has been received from a POS connector yet." (retry)="l.reload()">
    @if (l.data(); as rows) {
      <div class="tablewrap" style="max-height:none"><table><thead><tr><th>Received</th><th>Status</th><th>Orders</th><th>New</th><th>Updated</th><th>Unchanged</th><th>Rejected</th><th>Error</th><th></th></tr></thead><tbody>
        @for (r of rows; track r.id) { <tr><td class="left">{{ r.receivedAt | date: 'MMM d, h:mm:ss a' }}</td><td><span class="pill" [ngClass]="'ls-' + r.status.toLowerCase()">{{ r.status }}</span></td>
          <td>{{ n(r.orders) }}</td><td>{{ n(r.inserted) }}</td><td>{{ n(r.updated) }}</td><td>{{ n(r.unchanged) }}</td><td>{{ n(r.rejected) }}</td><td class="left">{{ r.error }}</td>
          <td>@if (r.retryable) { <button class="btn" (click)="retry(r)">Retry</button> } @else if (r.retriedAt) { <small style="color:var(--mut)">retried</small> }</td></tr> }
      </tbody></table></div>
    }
    </app-state>
  </div>`
})
export class Pos {
  private api = inject(Api); private st = inject(Store); private toasts = inject(Toasts);
  n = num; stateOf = (s: string) => STATE[s] ?? [s, ''];
  s = query(() => { this.st.dataTick(); return this.api.get<PosStatus>('/api/pos/status'); });
  l = query(() => { this.st.dataTick(); return this.api.get<PosLog[]>('/api/pos/logs', { limit: 50 }); });
  async retry(r: PosLog) { try { await this.api.post('/api/pos/logs/' + r.id + '/retry'); this.toasts.ok('Retried the delivery'); this.l.reload(); this.s.reload(); } catch (e) { this.toasts.error(Api.message(e)); } }
}
