import { Component, computed, inject, signal } from '@angular/core';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { query } from '../core/query';
import { CustomerDetail, CustomerRow, CustomerSummary, Page } from '../core/models';
import { money, money0, niceDate, niceDateTime, num } from '../core/fmt';
import { ChartComponent } from '../shared/chart.component';
import { barChart } from '../shared/charts';
import { KpiComponent, PagerComponent, SegComponent, StateComponent } from '../shared/ui';
import { ModalComponent } from '../shared/modal';

@Component({
  selector: 'app-customers', imports: [ChartComponent, KpiComponent, StateComponent, PagerComponent, SegComponent, ModalComponent],
  template: `
  <div class="note"><b>Privacy:</b> the POS has no customer records. Guests are recognised only by a phone number typed at the till. Phone numbers are never stored: each guest is a one-way hash plus the last 4 digits, and e-mail addresses are not imported.</div>
  <app-state [loading]="s.loading()" [error]="s.error()" [has]="!!s.data()" [empty]="!!s.data() && s.data()!.summary.uniqueCustomers === 0" emptyTitle="No identifiable customers in this period" emptyText="No paid orders in this period carry a valid guest phone number." (retry)="s.reload()">
  @if (s.data(); as d) { @let x = d.summary;
    <div class="kpi-grid">
      <app-kpi label="Unique customers" [value]="n(x.uniqueCustomers)" accent="k1" [note]="'Identified on ' + x.coveragePct + '% of paid orders'" />
      <app-kpi label="Repeat customers" [value]="n(x.repeatCustomers)" accent="k3" [note]="x.repeatRatePct + '% ordered 2+ times'" />
      <app-kpi label="Avg orders per customer" [value]="x.avgOrdersPerCustomer + ''" accent="k4" [note]="'Most orders by one guest: ' + x.maxOrders" />
      <app-kpi label="Avg spend per customer" [value]="m(x.avgSpendPerCustomer)" accent="k2" [note]="m0(x.totalSpend) + ' net, identified guests'" />
    </div>
    <div class="grid" style="margin-top:16px">
      <div class="card c5"><h3>Purchase frequency</h3><div class="sub">Customers by number of orders in the period</div><div class="chart"><app-chart [config]="freq()" label="Purchase frequency" /></div></div>
      <div class="card c7"><h3>Coverage</h3><div class="sub">How much of the business this view can see</div>
        <dl class="kvl"><dt>Paid orders in period</dt><dd>{{ n(x.paidOrders) }}</dd><dt>With a valid guest phone</dt><dd>{{ n(x.ordersWithGuestPhone) }} ({{ x.coveragePct }}%)</dd><dt>Without</dt><dd>{{ n(x.paidOrders - x.ordersWithGuestPhone) }}</dd></dl>
        <div class="note">{{ d.note }}</div></div>
    </div>
  }
  </app-state>

  <h2 class="section">Top customers</h2>
  <div class="card">
    <div class="filters-row"><app-seg [options]="sorts" [value]="sort()" (changed)="sort.set($any($event)); page.set(0)" /></div>
    <app-state [loading]="t.loading()" [error]="t.error()" [has]="!!t.data()" (retry)="t.reload()">
    @if (t.data(); as r) {
      <div class="tablewrap"><table><thead><tr><th>Guest</th><th>Orders</th><th>Net spend</th><th>Avg order</th><th>First order</th><th>Last order</th></tr></thead><tbody>
        @for (c of r.items; track c.id) { <tr class="click" tabindex="0" (click)="open(c)" (keydown.enter)="open(c)"><td>{{ c.name }}</td><td>{{ n(c.orders) }}</td><td>{{ m(c.spend) }}</td><td>{{ m(c.avgOrder) }}</td><td>{{ nd(c.firstOrder) }}</td><td>{{ nd(c.lastOrder) }}</td></tr> }
        @empty { <tr><td colspan="6" class="empty">No customers</td></tr> }
      </tbody></table></div>
      <app-pager [page]="page()" [size]="size()" [total]="r.total" (pageChange)="page.set($event)" (sizeChange)="size.set($event); page.set(0)" />
    }
    </app-state>
  </div>

  @if (sel(); as c) {
    <app-modal [title]="c.name" (closed)="sel.set(null)">
      @if (detail.data(); as dd) { @if (dd.id === c.id) {
        <div class="kv"><div><small>Orders (paid)</small><b>{{ n(dd.orders) }}</b></div><div><small>Net spend</small><b>{{ m(dd.spend) }}</b></div><div><small>First order</small><b>{{ nd(dd.firstOrder) }}</b></div><div><small>Last order</small><b>{{ nd(dd.lastOrder) }}</b></div></div>
        <h4>Order history</h4>
        <div class="tablewrap"><table><thead><tr><th>Order</th><th>Time</th><th>Type</th><th>Status</th><th>Items</th><th>Total</th></tr></thead><tbody>
          @for (o of dd.history; track o.gid) { <tr><td>{{ o.orderNo }}</td><td>{{ dt(o.orderTs) }}</td><td>{{ o.orderType }}</td><td><span class="pill" [class]="'st-' + o.status">{{ o.status }}</span></td><td>{{ n(o.items) }}</td><td>{{ m(o.total) }}</td></tr> }</tbody></table></div>
      } } @else if (detail.error()) { <div class="form-error">{{ detail.error() }}</div> } @else { <div class="skeleton" style="height:160px"></div> }
    </app-modal>
  }`
})
export class Customers {
  private api = inject(Api); st = inject(Store);
  m = money; m0 = money0; n = num; nd = niceDate; dt = niceDateTime;
  sorts: [string, string][] = [['spend', 'By spend'], ['orders', 'By orders'], ['recent', 'Most recent']];
  sort = signal('spend'); page = signal(0); size = signal(25); sel = signal<CustomerRow | null>(null);
  s = query(() => { this.st.dataTick(); return this.api.get<CustomerSummary>('/api/customers/summary', this.st.params()); });
  t = query(() => { this.st.dataTick(); return this.api.get<Page<CustomerRow>>('/api/customers', this.st.params({ sort: this.sort(), page: this.page(), size: this.size() })); });
  detail = query(async () => { const c = this.sel(); return c ? this.api.get<CustomerDetail>('/api/customers/' + c.id) : null; });
  freq = computed(() => { const f = this.s.data()?.frequency ?? []; return barChart(f.map(x => x.bucket), [{ label: 'Customers', data: f.map(x => x.customers), color: '#b5301f' }], 'num'); });
  open(c: CustomerRow) { this.sel.set(c); }
}
