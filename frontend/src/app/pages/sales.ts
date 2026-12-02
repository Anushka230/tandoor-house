import { Component, computed, inject, signal } from '@angular/core';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { query } from '../core/query';
import { Breakdown, Summary } from '../core/models';
import { DOW, DOW_LONG, hourLabel, money, money0, num, num1, pct, periodLabel } from '../core/fmt';
import { ChartComponent } from '../shared/chart.component';
import { barChart, donut, lineChart } from '../shared/charts';
import { KpiComponent, SegComponent, StateComponent } from '../shared/ui';

type G = 'day' | 'week' | 'month' | 'year';
@Component({
  selector: 'app-sales', imports: [ChartComponent, KpiComponent, SegComponent, StateComponent],
  template: `
  <div class="rowflex" style="margin-bottom:12px"><span class="sub" style="margin:0">Group trends by</span>
    <app-seg [options]="grans" [value]="gran() || (b.data()?.granularity ?? 'month')" (changed)="gran.set($any($event))" /></div>
  <app-state [loading]="t.loading() || b.loading()" [error]="t.error() || b.error()" [has]="!!t.data() && !!b.data()" [empty]="!!t.data() && t.data()!.kpis.orders === 0" (retry)="reload()">
  @if (t.data(); as d) { @if (b.data(); as x) {
    <div class="kpi-grid">
      <app-kpi label="Net sales" [value]="m0(d.kpis.netSales)" accent="k1" />
      <app-kpi label="Paid orders" [value]="n(d.kpis.orders)" accent="k3" />
      <app-kpi label="Average order value" [value]="m(d.kpis.avgOrderValue)" accent="k4" />
      <app-kpi label="Days with sales" [value]="n(d.kpis.operatingDays)" accent="k2" />
    </div>

    <div class="grid" style="margin-top:16px">
      <div class="card c12"><div class="head"><div><h3>Revenue trend</h3><div class="sub">Net sales, gross item sales and billed tax by {{ x.granularity }}</div></div></div>
        <div class="chart tall"><app-chart [config]="revenue()" label="Revenue trend" /></div></div>
      <div class="card c6"><h3>Orders over time</h3><div class="sub">Paid orders per {{ x.granularity }}</div><div class="chart"><app-chart [config]="orders()" label="Orders over time" /></div></div>
      <div class="card c6"><h3>Average order value trend</h3><div class="sub">Net sales ÷ paid orders</div><div class="chart"><app-chart [config]="aov()" label="Average order value" /></div></div>

      <div class="card c4"><h3>Revenue by order type</h3><div class="sub">Net sales</div><div class="chart"><app-chart [config]="types()" label="Revenue by order type" /></div></div>
      <div class="card c8"><h3>Revenue by day of week</h3><div class="sub">Total net sales and average per day traded</div><div class="chart"><app-chart [config]="weekday()" label="Revenue by day of week" /></div></div>
      <div class="card c12"><h3>Revenue by hour of day</h3><div class="sub">Net sales and orders by the hour the order was placed (observed, not opening hours)</div><div class="chart"><app-chart [config]="hours()" label="Revenue by hour" /></div></div>
    </div>

    <h2 class="section">Order types <small>exactly as the POS records them; spelling variants (CarryOut / Carryout, OpenTable / Open Table) are merged</small></h2>
    <div class="card"><div class="tablewrap"><table><thead><tr><th>Order type</th><th>Orders</th><th>Net sales</th><th>Billed incl. tax</th><th>Avg order</th><th>Share of net</th></tr></thead><tbody>
      @for (r of x.byType; track r.orderType) { <tr><td>{{ r.orderType }}</td><td>{{ n(r.orders) }}</td><td>{{ m(r.netSales) }}</td><td>{{ m(r.billedTotal) }}</td><td>{{ m(r.avgOrderValue) }}</td><td>{{ p(r.netSales / (d.kpis.netSales || 1)) }}</td></tr> }
    </tbody></table></div>
      <div class="note">"DR", "Carryout Ticket" and "TO GO" are shown as stored. Their business meaning is not in the data export: please confirm with the POS vendor before grouping them.</div></div>

    <h2 class="section">Discounts <small>order-level discount amount, plus coupons applied on bills</small></h2>
    <div class="kpi-grid">
      <app-kpi label="Total discounts" [value]="m(x.discounts.totalDiscounts)" accent="k6" [note]="p(x.discounts.totalDiscounts / (x.discounts.grossSales || 1)) + ' of gross item sales'" />
      <app-kpi label="Discounted orders" [value]="n(x.discounts.discountedOrders)" accent="k6" [note]="p(x.discounts.discountedOrders / (d.kpis.orders || 1)) + ' of paid orders'" />
      <app-kpi label="Average discount" [value]="m(x.discounts.avgDiscount)" accent="k6" note="Per discounted order" />
      <app-kpi label="Coupons applied" [value]="m(x.discounts.coupons)" accent="k6" [note]="n(x.discounts.couponOrders) + ' orders'" />
    </div>
    <div class="card" style="margin-top:14px"><div class="chart short"><app-chart [config]="disc()" label="Discounts over time" /></div></div>

    <h2 class="section">Sales tax</h2>
    <div class="grid">
      <div class="card c4"><dl class="kvl"><dt>Tax collected</dt><dd><b>{{ m(x.tax.totalTax) }}</b></dd><dt>Effective rate</dt><dd>{{ p(x.tax.totalTax / (x.tax.netSales || 1)) }} of net sales</dd><dt>Service charges</dt><dd>{{ m(x.tax.serviceCharge) }}</dd></dl>
        <div class="tablewrap"><table><thead><tr><th>Tax rate on order</th><th>Orders</th><th>Tax</th></tr></thead><tbody>@for (r of x.tax.byRate; track r.rate) { <tr><td>{{ num1(r.rate) }}%</td><td>{{ n(r.orders) }}</td><td>{{ m(r.tax) }}</td></tr> }</tbody></table></div></div>
      <div class="card c8"><div class="chart short"><app-chart [config]="tax()" label="Tax over time" /></div></div>
    </div>

    <h2 class="section">Tips / gratuity</h2>
    <div class="grid">
      <div class="card c4"><dl class="kvl"><dt>Tips on payments</dt><dd><b>{{ m(x.gratuity.tipsFromPayments) }}</b></dd><dt>Orders with a tip</dt><dd>{{ n(x.gratuity.ordersWithTip) }}</dd><dt>Average tip</dt><dd>{{ m(x.gratuity.avgTip) }}</dd>
        <dt>Tips ÷ net sales</dt><dd>{{ p(x.gratuity.tipsFromPayments / (x.gratuity.netSales || 1)) }}</dd><dt>Order-level gratuity field</dt><dd>{{ m(x.gratuity.orderGratuityField) }}</dd></dl>
        <div class="note">@if (x.gratuity.firstTipDate) { Tip amounts appear in the payment records from {{ x.gratuity.firstTipDate }}; earlier years carry no tip data (not zero tips). } @else { No tip data in this period. }</div></div>
      <div class="card c8"><div class="chart short"><app-chart [config]="tips()" label="Tips over time" /></div></div>
    </div>
  } }
  </app-state>`
})
export class Sales {
  private api = inject(Api); private s = inject(Store);
  grans: [string, string][] = [['day', 'Daily'], ['week', 'Weekly'], ['month', 'Monthly'], ['year', 'Yearly']];
  gran = signal<G | ''>('');
  t = query(() => { this.s.dataTick(); return this.api.get<Summary>('/api/dashboard/summary', this.s.params()); });
  b = query(() => { this.s.dataTick(); return this.api.get<Breakdown>('/api/sales/breakdown', this.s.params({ granularity: this.gran() || undefined })); });
  trendQ = query(() => { this.s.dataTick(); return this.api.get<{ granularity: string; points: Summary['trend'] }>('/api/sales/trend', this.s.params({ granularity: this.gran() || undefined })); });
  reload() { this.t.reload(); this.b.reload(); this.trendQ.reload(); }
  m = money; m0 = money0; n = num; num1 = num1; p = (v: number) => pct(v);

  private pts = computed(() => this.trendQ.data()?.points ?? []);
  private g = computed(() => this.trendQ.data()?.granularity ?? 'month');
  private lbl = computed(() => this.pts().map(t => periodLabel(t.period, this.g())));
  revenue = computed(() => lineChart(this.lbl(), [{ label: 'Net sales', data: this.pts().map(t => t.netSales), fill: true, color: '#b5301f' }, { label: 'Gross item sales', data: this.pts().map(t => t.grossSales), color: '#e0a526', dashed: true }, { label: 'Tax', data: this.pts().map(t => t.tax), color: '#2a7f8e' }]));
  orders = computed(() => barChart(this.lbl(), [{ label: 'Paid orders', data: this.pts().map(t => t.orders), color: '#2f7d52' }], 'num'));
  aov = computed(() => lineChart(this.lbl(), [{ label: 'Average order value', data: this.pts().map(t => t.avgOrderValue), color: '#7a4a7e', fill: true }]));
  types = computed(() => { const x = this.b.data(); return donut(x?.byType.map(r => r.orderType) ?? [], x?.byType.map(r => r.netSales) ?? []); });
  weekday = computed(() => { const x = this.b.data(); return barChart(x?.byWeekday.map(r => DOW[r.dow]) ?? [], [{ label: 'Net sales', data: x?.byWeekday.map(r => r.netSales) ?? [], color: '#b5301f' }, { label: 'Net per day traded', data: x?.byWeekday.map(r => r.netPerDay) ?? [], color: '#e0a526' }]); });
  hours = computed(() => { const x = this.b.data(); return lineChart(x?.byHour.map(r => hourLabel(r.hour)) ?? [], [{ label: 'Net sales', data: x?.byHour.map(r => r.netSales) ?? [], type: 'bar', color: '#b5301f' }, { label: 'Orders', data: x?.byHour.map(r => r.orders) ?? [], axis: 'y2', color: '#2a7f8e' }]); });
  disc = computed(() => { const x = this.b.data(); const s = x?.discounts.series ?? []; return lineChart(s.map(r => periodLabel(r.period, x?.granularity ?? 'month')), [{ label: 'Discounts', data: s.map(r => r.discounts), type: 'bar', color: '#c9804f' }, { label: 'Coupons', data: s.map(r => r.coupons), type: 'bar', color: '#7a4a7e' }]); });
  tax = computed(() => { const x = this.b.data(); const s = x?.tax.series ?? []; return lineChart(s.map(r => periodLabel(r.period, x?.granularity ?? 'month')), [{ label: 'Tax collected', data: s.map(r => r.tax), fill: true, color: '#2a7f8e' }]); });
  tips = computed(() => { const x = this.b.data(); const s = x?.gratuity.series ?? []; return lineChart(s.map(r => periodLabel(r.period, x?.granularity ?? 'month')), [{ label: 'Tips', data: s.map(r => r.tips), type: 'bar', color: '#e0a526' }]); });
  dowLong = DOW_LONG;
}
