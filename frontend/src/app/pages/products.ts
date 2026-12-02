import { Component, computed, inject, signal } from '@angular/core';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { query } from '../core/query';
import { Page, ProductRow, ProductSummary } from '../core/models';
import { download, money, money0, num, share } from '../core/fmt';
import { ChartComponent } from '../shared/chart.component';
import { barChart, donut } from '../shared/charts';
import { KpiComponent, PagerComponent, SegComponent, StateComponent } from '../shared/ui';

@Component({
  selector: 'app-products', imports: [ChartComponent, KpiComponent, StateComponent, PagerComponent, SegComponent],
  template: `
  <app-state [loading]="s.loading()" [error]="s.error()" [has]="!!s.data()" (retry)="s.reload()">
  @if (s.data(); as d) {
    <div class="kpi-grid">
      <app-kpi label="Menu items" [value]="n(d.totals.items)" accent="k1" note="Items in the POS menu" />
      <app-kpi label="Items that sold" [value]="n(d.totals.itemsSold)" accent="k3" [note]="n(d.totals.items - d.totals.itemsSold) + ' had no sales in this period'" />
      <app-kpi label="Units sold" [value]="n(d.totals.qty)" accent="k4" />
      <app-kpi label="Product revenue" [value]="m0(d.totals.revenue)" accent="k2" note="List price × quantity (before discounts)" />
    </div>
    <div class="note">{{ d.note }}</div>

    <div class="grid" style="margin-top:6px">
      <div class="card c6"><div class="head"><div><h3>Top-selling products</h3><div class="sub">Ranked by {{ metric() === 'qty' ? 'units sold' : 'revenue' }}</div></div>
        <app-seg [options]="metrics" [value]="metric()" (changed)="metric.set($any($event))" /></div><div class="chart tall"><app-chart [config]="topChart()" label="Top products" /></div></div>
      <div class="card c6"><h3>Lowest-selling products</h3><div class="sub">Fewest units among items that sold at least once (disabled items excluded)</div><div class="chart tall"><app-chart [config]="lowChart()" label="Lowest-selling products" /></div></div>

      <div class="card c5"><h3>Category performance</h3><div class="sub">Category ids are the POS's numeric ids. The export has no category names, so none are invented.</div>
        <div class="chart"><app-chart [config]="catChart()" label="Revenue by category id" /></div></div>
      <div class="card c7"><div class="tablewrap"><table><thead><tr><th>Category id</th><th>Menu items</th><th>Items sold</th><th>Units</th><th>Revenue</th><th>Share</th></tr></thead><tbody>
        @for (c of d.categories; track c.category) { <tr><td>{{ c.category ?? 'None' }}</td><td>{{ n(c.items) }}</td><td>{{ n(c.itemsSold) }}</td><td>{{ n(c.qty) }}</td><td>{{ m(c.revenue) }}</td><td>{{ sh(c.revenue, d.totals.revenue) }}</td></tr> }
      </tbody></table></div></div>
    </div>

    @if (d.neverSold.length) {
      <h2 class="section">Enabled items with no sales <small>in this period</small></h2>
      <div class="card"><div class="chips">@for (p of d.neverSold; track p.itemGid) { <span class="pill">{{ p.name }}</span> }</div></div>
    }
  }
  </app-state>

  <h2 class="section">All products <small>server-side search, sort and paging</small></h2>
  <div class="card">
    <div class="filters-row">
      <input type="search" placeholder="Search name or item code…" aria-label="Search products" [value]="search()" (input)="onSearch($any($event.target).value)">
      <select aria-label="Category" [value]="cat()" (change)="cat.set($any($event.target).value); page.set(0)"><option value="">All category ids</option>@for (c of s.data()?.categories ?? []; track c.category) { <option [value]="c.category">Category {{ c.category }}</option> }</select>
      <span class="grow"></span><button class="btn" (click)="export()">Export this page (CSV)</button>
    </div>
    <app-state [loading]="l.loading()" [error]="l.error()" [has]="!!l.data()" (retry)="l.reload()">
    @if (l.data(); as r) {
      <div class="tablewrap"><table><thead><tr>
        <th (click)="sortBy('name')" [class.sorted]="sort() === 'name'" [class.asc]="sort() === 'name' && asc()">Product</th><th class="nosort">Code</th>
        <th (click)="sortBy('category')" [class.sorted]="sort() === 'category'" [class.asc]="sort() === 'category' && asc()">Category id</th>
        <th (click)="sortBy('listPrice')" [class.sorted]="sort() === 'listPrice'" [class.asc]="sort() === 'listPrice' && asc()">List price</th>
        <th (click)="sortBy('qty')" [class.sorted]="sort() === 'qty'" [class.asc]="sort() === 'qty' && asc()">Qty sold</th>
        <th (click)="sortBy('revenue')" [class.sorted]="sort() === 'revenue'" [class.asc]="sort() === 'revenue' && asc()">Revenue</th>
        <th (click)="sortBy('avgPrice')" [class.sorted]="sort() === 'avgPrice'" [class.asc]="sort() === 'avgPrice' && asc()">Avg selling price</th>
        <th (click)="sortBy('orders')" [class.sorted]="sort() === 'orders'" [class.asc]="sort() === 'orders' && asc()">Orders</th><th class="nosort">Performance</th></tr></thead><tbody>
        @for (p of r.items; track p.itemGid) { <tr [class.void]="p.disabled">
          <td>{{ p.name }}@if (p.disabled) { <span class="pill" style="margin-left:6px">disabled</span> }</td><td class="mono">{{ p.itemCode }}</td><td>{{ p.category ?? '–' }}</td>
          <td>{{ p.listPrice === null ? '–' : m(p.listPrice) }}</td><td>{{ n(p.qty) }}</td><td>{{ m(p.revenue) }}</td><td>{{ p.avgPrice === null ? '–' : m(p.avgPrice) }}</td><td>{{ n(p.orders) }}</td>
          <td><div class="bar2" [title]="sh(p.revenue, max())"><i [style.width.%]="max() ? p.revenue / max() * 100 : 0"></i></div></td></tr> }
        @empty { <tr><td colspan="9" class="empty">No matching products</td></tr> }
      </tbody></table></div>
      <app-pager [page]="page()" [size]="size()" [total]="r.total" (pageChange)="page.set($event)" (sizeChange)="size.set($event); page.set(0)" />
    }
    </app-state>
  </div>`
})
export class Products {
  private api = inject(Api); st = inject(Store);
  m = money; m0 = money0; n = num; sh = share;
  metrics: [string, string][] = [['qty', 'Quantity'], ['revenue', 'Revenue']];
  metric = signal<'qty' | 'revenue'>('qty');
  search = signal(''); cat = signal(''); sort = signal('revenue'); asc = signal(false); page = signal(0); size = signal(25);
  private timer?: ReturnType<typeof setTimeout>;

  s = query(() => { this.st.dataTick(); return this.api.get<ProductSummary>('/api/products/summary', this.st.params()); });
  l = query(() => { this.st.dataTick(); return this.api.get<Page<ProductRow>>('/api/products', this.st.params({ q: this.search(), category: this.cat(), sort: this.sort(), dir: this.asc() ? 'asc' : 'desc', page: this.page(), size: this.size() })); });
  max = computed(() => Math.max(0, ...(this.l.data()?.items.map(i => i.revenue) ?? [0])));

  topChart = computed(() => { const d = this.s.data(); const rows = (this.metric() === 'qty' ? d?.topByQuantity : d?.topByRevenue) ?? [];
    return barChart(rows.map(r => r.name), [{ label: this.metric() === 'qty' ? 'Units sold' : 'Revenue', data: rows.map(r => this.metric() === 'qty' ? r.qty : r.revenue), color: '#b5301f' }], this.metric() === 'qty' ? 'num' : 'money', { horizontal: true }); });
  lowChart = computed(() => { const rows = this.s.data()?.lowestSelling ?? []; return barChart(rows.map(r => r.name), [{ label: 'Units sold', data: rows.map(r => r.qty), color: '#e0a526' }], 'num', { horizontal: true }); });
  catChart = computed(() => { const all = (this.s.data()?.categories ?? []).filter(x => x.revenue > 0), c = all.slice(0, 7), rest = all.slice(7).reduce((a, x) => a + x.revenue, 0); return donut([...c.map(x => 'Category ' + (x.category ?? '–')), ...(rest > 0 ? ['All other categories'] : [])], [...c.map(x => x.revenue), ...(rest > 0 ? [rest] : [])]); });

  onSearch(v: string) { clearTimeout(this.timer); this.timer = setTimeout(() => { this.search.set(v); this.page.set(0); }, 300); }
  sortBy(c: string) { this.asc.set(this.sort() === c ? !this.asc() : c === 'name' || c === 'category'); this.sort.set(c); this.page.set(0); }
  export() { const r = this.l.data()?.items ?? []; download('products', [['Product', 'Code', 'Category id', 'List price', 'Qty sold', 'Revenue', 'Avg selling price', 'Orders'], ...r.map(p => [p.name, p.itemCode, p.category, p.listPrice, p.qty, p.revenue, p.avgPrice, p.orders])]); }
}
