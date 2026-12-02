import { Component, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { query } from '../core/query';
import { Page, PaymentRow, PaymentSummary } from '../core/models';
import { cap, download, money, money0, niceDateTime, num, periodLabel, share } from '../core/fmt';
import { ChartComponent } from '../shared/chart.component';
import { barChart, donut, lineChart } from '../shared/charts';
import { KpiComponent, PagerComponent, StateComponent } from '../shared/ui';

@Component({
  selector: 'app-payments', imports: [ChartComponent, KpiComponent, StateComponent, PagerComponent, RouterLink],
  template: `
  <app-state [loading]="s.loading()" [error]="s.error()" [has]="!!s.data()" [empty]="!!s.data() && s.data()!.totals.paymentRecords === 0" (retry)="s.reload()">
  @if (s.data(); as d) { @let t = d.totals;
    <div class="kpi-grid">
      <app-kpi label="Total payments" [value]="m0(t.totalPayments)" accent="k3" [note]="n(t.paymentRecords) + ' payment records on ' + n(t.orders) + ' orders'" />
      <app-kpi label="Cash" [value]="m0(grp('cash'))" accent="k1" [note]="sh(grp('cash'), t.totalPayments) + ' of payments'" />
      <app-kpi label="Card" [value]="m0(grp('card'))" accent="k4" [note]="sh(grp('card'), t.totalPayments) + ' of payments'" />
      <app-kpi label="Other methods" [value]="m0(grp('other'))" accent="k5" [note]="otherNames()" />
      <app-kpi label="Tips" [value]="m(t.tips)" accent="k2" [note]="n(t.tippedPayments) + ' tipped payments'" />
      <app-kpi label="Change given back" [value]="m(t.changeGiven)" accent="k6" note="Positive change on cash tenders" />
      <app-kpi label="Split-payment orders" [value]="n(t.splitPaymentOrders)" accent="k3" note="Orders paid with 2+ tenders, each counted once" />
      <app-kpi label="Billed vs collected" [value]="m0(t.billedTotal - t.collectedFromTenders)" accent="k1" [note]="n(t.ordersWithDifference) + ' orders differ by more than 2¢'" />
    </div>
    <div class="note">Payments are the applied amount of each payment <b>detail</b> (tendered − change). Payment headers are never added on top, so a split bill is not double-counted. The small "billed vs collected" gap comes from the POS records themselves; see <a routerLink="/imports">Data Import → reconciliation</a> and <a routerLink="/definitions">Definitions</a>.</div>

    <div class="grid" style="margin-top:6px">
      <div class="card c4"><h3>Payment distribution</h3><div class="sub">Cash, card and other, by applied amount</div><div class="chart"><app-chart [config]="groupChart()" label="Payment distribution" /></div></div>
      <div class="card c4"><h3>Card type breakdown</h3><div class="sub">Card payments only</div><div class="chart"><app-chart [config]="cardChart()" label="Card types" /></div></div>
      <div class="card c4"><h3>Payment types</h3><div class="sub">As recorded by the POS</div><div class="tablewrap"><table><thead><tr><th>Type</th><th>Payments</th><th>Amount</th></tr></thead><tbody>
        @for (r of d.byType; track r.paymentType) { <tr><td>{{ r.paymentType }}</td><td>{{ n(r.payments) }}</td><td>{{ m(r.amount) }}</td></tr> }</tbody></table></div></div>
      <div class="card c12"><h3>Payment trends</h3><div class="sub">Cash, card and other by {{ d.granularity }}, with tips</div><div class="chart tall"><app-chart [config]="trendChart()" label="Payment trends" /></div></div>
    </div>
  }
  </app-state>

  <h2 class="section">Payment transactions <small>one row per tender (a split payment shows several rows)</small></h2>
  <div class="card">
    <div class="filters-row">
      <input type="search" placeholder="Order number…" aria-label="Search order number" [value]="q()" (input)="onSearch($any($event.target).value)">
      <select aria-label="Method" [value]="method()" (change)="method.set($any($event.target).value); page.set(0)"><option value="">All methods</option><option value="card">Card</option><option value="cash">Cash</option><option value="other">Other</option></select>
      <span class="grow"></span><button class="btn" (click)="export()">Export this page (CSV)</button>
    </div>
    <app-state [loading]="tx.loading()" [error]="tx.error()" [has]="!!tx.data()" (retry)="tx.reload()">
    @if (tx.data(); as r) {
      <div class="tablewrap"><table><thead><tr><th>Order</th><th>Time</th><th>Method</th><th>Card type</th><th>Tendered</th><th>Change</th><th>Applied</th><th>Tip</th><th>Bill #</th></tr></thead><tbody>
        @for (p of r.items; track p.gid) { <tr><td>{{ p.orderNo }}</td><td>{{ dt(p.orderTs) }}</td><td><span class="pill" [class]="'g-' + p.group">{{ p.paymentType }}</span></td><td>{{ p.cardType || '–' }}</td>
          <td>{{ m(p.amount) }}</td><td>{{ m(p.change) }}</td><td><b>{{ m(p.applied) }}</b></td><td>{{ p.tip ? m(p.tip) : '–' }}</td><td>{{ p.billNo ?? '–' }}</td></tr> }
        @empty { <tr><td colspan="9" class="empty">No payments match</td></tr> }
      </tbody></table></div>
      <app-pager [page]="page()" [size]="size()" [total]="r.total" (pageChange)="page.set($event)" (sizeChange)="size.set($event); page.set(0)" />
    }
    </app-state>
  </div>`
})
export class Payments {
  private api = inject(Api); st = inject(Store);
  m = money; m0 = money0; n = num; sh = share; dt = niceDateTime;
  q = signal(''); method = signal(''); page = signal(0); size = signal(25); private timer?: ReturnType<typeof setTimeout>;
  s = query(() => { this.st.dataTick(); return this.api.get<PaymentSummary>('/api/payments/summary', this.st.params()); });
  tx = query(() => { this.st.dataTick(); return this.api.get<Page<PaymentRow>>('/api/payments/transactions', this.st.params({ q: this.q(), method: this.method(), page: this.page(), size: this.size() })); });
  grp = (g: string) => this.s.data()?.byGroup.find(x => x.group === g)?.amount ?? 0;
  otherNames = computed(() => (this.s.data()?.byType.filter(t => t.paymentType !== 'Cash' && t.paymentType !== 'CreditCard').map(t => t.paymentType).join(', ')) || 'None recorded');

  groupChart = computed(() => { const g = this.s.data()?.byGroup ?? []; return donut(g.map(x => cap(x.group)), g.map(x => x.amount), 'money', g.map(x => x.group === 'card' ? '#2a7f8e' : x.group === 'cash' ? '#2f7d52' : '#7a4a7e')); });
  cardChart = computed(() => { const c = this.s.data()?.cardTypes ?? []; return barChart(c.map(x => x.cardType), [{ label: 'Card payments', data: c.map(x => x.amount), color: '#2a7f8e' }], 'money'); });
  trendChart = computed(() => { const d = this.s.data(); const t = d?.trend ?? []; return lineChart(t.map(x => periodLabel(x.period, d?.granularity ?? 'month')), [
    { label: 'Card', data: t.map(x => x.card), color: '#2a7f8e', fill: true }, { label: 'Cash', data: t.map(x => x.cash), color: '#2f7d52' }, { label: 'Other', data: t.map(x => x.other), color: '#7a4a7e' }, { label: 'Tips', data: t.map(x => x.tips), color: '#e0a526', dashed: true }]); });

  onSearch(v: string) { clearTimeout(this.timer); this.timer = setTimeout(() => { this.q.set(v); this.page.set(0); }, 300); }
  export() { const r = this.tx.data()?.items ?? []; download('payments', [['Order', 'Time', 'Type', 'Card type', 'Tendered', 'Change', 'Applied', 'Tip', 'Bill #'], ...r.map(p => [p.orderNo, p.orderTs, p.paymentType, p.cardType, p.amount, p.change, p.applied, p.tip, p.billNo])]); }
}
