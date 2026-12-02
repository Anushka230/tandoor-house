import { Component, computed, inject } from '@angular/core';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { query } from '../core/query';
import { Performance } from '../core/models';
import { DOW, DOW_LONG, hourLabel, money, money0, niceDate, num, num1 } from '../core/fmt';
import { ChartComponent } from '../shared/chart.component';
import { barChart, lineChart } from '../shared/charts';
import { KpiComponent, StateComponent } from '../shared/ui';

@Component({
  selector: 'app-performance', imports: [ChartComponent, KpiComponent, StateComponent],
  template: `
  <app-state [loading]="q.loading()" [error]="q.error()" [has]="!!q.data()" [empty]="!!q.data() && q.data()!.summary.orders === 0" (retry)="q.reload()">
  @if (q.data(); as d) { @let s = d.summary;
    <div class="kpi-grid">
      <app-kpi label="Days with sales" [value]="n(s.operatingDays)" accent="k1" note="Days that had at least one paid order" />
      <app-kpi label="Avg orders per day" [value]="n1(s.avgOrdersPerDay)" accent="k3" note="Paid orders ÷ days with sales" />
      <app-kpi label="Revenue per operating day" [value]="m(s.revenuePerOperatingDay)" accent="k2" note="Net sales ÷ days with sales" />
      <app-kpi label="Peak hour (orders)" [value]="d.peakOrderHour ? hl(d.peakOrderHour.hour) : '–'" accent="k4" [note]="d.peakOrderHour ? n(d.peakOrderHour.orders) + ' orders' : ''" />
    </div>
    <div class="note">{{ d.note }} A "day with sales" is a calendar day that has at least one paid order, so closed days are not counted against the averages.</div>

    <div class="grid" style="margin-top:6px">
      <div class="card c8"><h3>Orders and sales by hour</h3><div class="sub">Peak sales hour: {{ d.peakSalesHour ? hl(d.peakSalesHour.hour) + ' (' + m0(d.peakSalesHour.netSales) + ')' : '–' }}</div><div class="chart tall"><app-chart [config]="hours()" label="Orders and sales by hour" /></div></div>
      <div class="card c4"><h3>Weekday vs weekend</h3><div class="sub">Per day traded</div>
        <div class="tablewrap"><table><thead><tr><th>Part of week</th><th>Days</th><th>Orders/day</th><th>Net/day</th></tr></thead><tbody>
          @for (r of d.weekdayVsWeekend; track r.part) { <tr><td>{{ r.part }}</td><td>{{ n(r.days) }}</td><td>{{ n1(r.ordersPerDay) }}</td><td>{{ m0(r.netPerDay) }}</td></tr> }</tbody></table></div>
        <div class="chart short" style="margin-top:10px"><app-chart [config]="wk()" label="Weekday versus weekend" /></div></div>

      <div class="card c6"><h3>Busiest days of the week</h3><div class="sub">Net sales per day traded</div><div class="chart"><app-chart [config]="dow()" label="Net sales by weekday" /></div></div>
      <div class="card c6"><h3>Orders per day by weekday</h3><div class="sub">Average paid orders on each weekday</div><div class="chart"><app-chart [config]="dowOrders()" label="Orders by weekday" /></div></div>

      <div class="card c12"><h3>When orders arrive</h3><div class="sub">Order counts by weekday and hour (darker = busier)</div>
        <div class="heatgrid" role="img" aria-label="Heat map of orders by weekday and hour">
          <div class="lbl"></div>@for (h of hrs; track h) { <div class="lbl" style="justify-content:center;padding:0">{{ h }}</div> }
          @for (r of rows; track r) { <div class="lbl">{{ dn(r) }}</div>@for (h of hrs; track h) { <div [style.background]="color(r, h)" [title]="dn(r) + ' ' + hl(h) + ': ' + n(cell(r, h)) + ' orders'">{{ cell(r, h) > 0 ? cell(r, h) : '' }}</div> } }
        </div></div>

      <div class="card c6"><h3>Busiest days by sales</h3><div class="tablewrap"><table><thead><tr><th>Date</th><th>Weekday</th><th>Orders</th><th>Net sales</th></tr></thead><tbody>
        @for (r of d.busiestDays; track r.date) { <tr><td>{{ nd(r.date) }}</td><td>{{ r.weekday }}</td><td>{{ n(r.orders) }}</td><td>{{ m(r.netSales) }}</td></tr> }</tbody></table></div></div>
      <div class="card c6"><h3>Busiest days by order count</h3><div class="tablewrap"><table><thead><tr><th>Date</th><th>Weekday</th><th>Orders</th><th>Net sales</th></tr></thead><tbody>
        @for (r of d.busiestDaysByOrders; track r.date) { <tr><td>{{ nd(r.date) }}</td><td>{{ r.weekday }}</td><td>{{ n(r.orders) }}</td><td>{{ m(r.netSales) }}</td></tr> }</tbody></table></div></div>
    </div>
  }
  </app-state>`
})
export class PerformancePage {
  private api = inject(Api); private st = inject(Store);
  m = money; m0 = money0; n = num; n1 = num1; hl = hourLabel; nd = niceDate; dn = (d: number) => DOW[d];
  rows = [1, 2, 3, 4, 5, 6, 7]; hrs = Array.from({ length: 24 }, (_, i) => i);
  q = query(() => { this.st.dataTick(); return this.api.get<Performance>('/api/performance', this.st.params()); });
  private grid = computed(() => { const g = new Map<string, number>(); for (const c of this.q.data()?.heatmap ?? []) g.set(c.dow + '-' + c.hour, c.orders); return g; });
  private mx = computed(() => Math.max(1, ...(this.q.data()?.heatmap.map(c => c.orders) ?? [1])));
  cell(r: number, h: number) { return this.grid().get(r + '-' + h) ?? 0; }
  color(r: number, h: number) { const v = this.cell(r, h); if (!v) return 'transparent'; const a = Math.pow(v / this.mx(), .7); return `rgba(181,48,31,${(.12 + a * .88).toFixed(2)})`; }

  hours = computed(() => { const h = this.q.data()?.byHour ?? []; return lineChart(h.map(x => hourLabel(x.hour)), [{ label: 'Net sales', data: h.map(x => x.netSales), type: 'bar', color: '#b5301f' }, { label: 'Orders', data: h.map(x => x.orders), axis: 'y2', color: '#2a7f8e' }]); });
  wk = computed(() => { const w = this.q.data()?.weekdayVsWeekend ?? []; return barChart(w.map(x => x.part.split(' ')[0]), [{ label: 'Net per day', data: w.map(x => x.netPerDay), color: '#e0a526' }]); });
  dow = computed(() => { const w = this.q.data()?.byWeekday ?? []; return barChart(w.map(x => DOW_LONG[x.dow]), [{ label: 'Net sales per day traded', data: w.map(x => x.netPerDay), color: '#b5301f' }]); });
  dowOrders = computed(() => { const w = this.q.data()?.byWeekday ?? []; return barChart(w.map(x => DOW_LONG[x.dow]), [{ label: 'Orders per day traded', data: w.map(x => x.ordersPerDay), color: '#2f7d52' }], 'num'); });
}
