import { Component, computed, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { query } from '../core/query';
import { Summary } from '../core/models';
import { delta, money, money0, num, niceDate, periodLabel, share } from '../core/fmt';
import { ChartComponent } from '../shared/chart.component';
import { barChart, donut, lineChart } from '../shared/charts';
import { KpiComponent, StateComponent } from '../shared/ui';

@Component({
  selector: 'app-overview', imports: [KpiComponent, StateComponent, ChartComponent, RouterLink],
  template: `
  <app-state [loading]="q.loading()" [error]="q.error()" [has]="!!q.data()" [empty]="!!q.data() && q.data()!.kpis.orders === 0 && q.data()!.kpis.cancelledOrders === 0" (retry)="q.reload()"
             emptyTitle="No orders in this period" emptyText="There are no orders for the selected dates. Pick a longer range, or All time.">
  @if (q.data(); as d) {
    @let k = d.kpis; @let p = d.previous;
    <div class="kpi-grid three">
      <app-kpi label="Net sales" [value]="m(k.netSales)" accent="k1" [change]="chg(k.netSales, p?.netSales)" note="Bill amount after discounts, before tax" />
      <app-kpi label="Gross item sales" [value]="m(k.grossSales)" accent="k2" [change]="chg(k.grossSales, p?.grossSales)" note="Menu price × quantity, before discounts" />
      <app-kpi label="Total orders" [value]="n(k.orders)" accent="k3" [change]="chg(k.orders, p?.orders)" [note]="k.cancelledOrders ? n(k.cancelledOrders) + ' cancelled orders not counted' : ''" />
      <app-kpi label="Average order value" [value]="m2(k.avgOrderValue)" accent="k4" [change]="chg(k.avgOrderValue, p?.avgOrderValue)" note="Net sales ÷ paid orders" />
      <app-kpi label="Items sold" [value]="n(k.itemsSold)" accent="k5" [change]="chg(k.itemsSold, p?.itemsSold)" note="Voided lines excluded" />
      <app-kpi label="Total discounts" [value]="m(k.discounts)" accent="k6" [change]="chg(k.discounts, p?.discounts)" [invert]="true" [note]="k.coupons ? 'plus ' + m(k.coupons) + ' in coupons' : ''" />
      <app-kpi label="Tax collected" [value]="m(k.tax)" accent="k1" [change]="chg(k.tax, p?.tax)" note="Sales tax on paid bills" />
      <app-kpi label="Tips / gratuity" [value]="m(k.tips)" accent="k2" [change]="chg(k.tips, p?.tips)" note="Recorded on payments (from 2026)" />
      <app-kpi label="Total payments" [value]="m(k.totalPayments)" accent="k3" [change]="chg(k.totalPayments, p?.totalPayments)" note="Cash + card + other, net of change given" />
    </div>
    @if (d.previousRange) { <p class="sub" style="margin:8px 2px">Compared with the previous period: {{ nice(d.previousRange.from) }} – {{ nice(d.previousRange.to) }}.</p> }

    <div class="grid" style="margin-top:6px">
      <div class="card c8"><div class="head"><div><h3>Sales and orders over time</h3><div class="sub">Net sales (line) and number of paid orders (bars), by {{ d.granularity }}</div></div></div>
        <div class="chart tall"><app-chart [config]="trend()" label="Net sales and orders over time" /></div></div>
      <div class="card c4"><h3>Net sales by order type</h3><div class="sub">As recorded by the POS</div>
        <div class="chart"><app-chart [config]="types()" label="Net sales by order type" /></div></div>

      <div class="card c4"><h3>Payments by method</h3><div class="sub">Applied amount (tendered − change)</div>
        <div class="chart"><app-chart [config]="methods()" label="Payments by method" /></div></div>
      <div class="card c4"><h3>Top 5 items by quantity</h3><div class="sub">Units sold in the period</div>
        <div class="chart"><app-chart [config]="top()" label="Top five items" /></div></div>
      <div class="card c4"><h3>At a glance</h3><div class="sub">Counts for the selected period</div>
        <dl class="kvl">
          <dt>Paid orders</dt><dd>{{ n(k.orders) }}</dd>
          <dt>Cancelled orders</dt><dd>{{ n(k.cancelledOrders) }}</dd>
          <dt>Still open</dt><dd>{{ n(k.openOrders) }}</dd>
          <dt>Days with sales</dt><dd>{{ n(k.operatingDays) }}</dd>
          <dt>Billed incl. tax</dt><dd>{{ m(k.billedTotal) }}</dd>
          <dt>Card / cash / other</dt><dd>{{ sh(k.card, k.totalPayments) }} / {{ sh(k.cash, k.totalPayments) }} / {{ sh(k.other, k.totalPayments) }}</dd>
        </dl>
        <a class="btn" routerLink="/definitions">How these are calculated</a></div>
    </div>
  }
  </app-state>`
})
export class Overview {
  private api = inject(Api); private s = inject(Store);
  q = query(() => { this.s.dataTick(); return this.api.get<Summary>('/api/dashboard/summary', this.s.params()); });
  m = money0; m2 = money; n = num; nice = niceDate; sh = share;
  chg = (cur: number, prev: number | null | undefined) => this.q.data()?.previous ? delta(cur, prev) : undefined;

  trend = computed(() => { const d = this.q.data(); if (!d) return lineChart([], []);
    return lineChart(d.trend.map(t => periodLabel(t.period, d.granularity)), [
      { label: 'Net sales', data: d.trend.map(t => t.netSales), fill: true, color: '#b5301f' },
      { label: 'Paid orders', data: d.trend.map(t => t.orders), type: 'bar', axis: 'y2', color: '#e0a526' }]); });
  types = computed(() => { const d = this.q.data(); return donut(d?.byType.map(t => t.orderType) ?? [], d?.byType.map(t => t.netSales) ?? []); });
  methods = computed(() => { const d = this.q.data(); return donut(d?.methods.map(t => t.method) ?? [], d?.methods.map(t => t.amount) ?? [], 'money', ['#2a7f8e', '#2f7d52', '#7a4a7e']); });
  top = computed(() => { const d = this.q.data(); return barChart(d?.topItems.map(t => t.name) ?? [], [{ label: 'Units sold', data: d?.topItems.map(t => t.qty) ?? [], color: '#b5301f' }], 'num', { horizontal: true }); });
}
