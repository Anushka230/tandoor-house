import { Component, effect, inject, signal } from '@angular/core';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { query } from '../core/query';
import { OrderDetail, OrderRow, Page } from '../core/models';
import { download, money, niceDateTime, num } from '../core/fmt';
import { PagerComponent, StateComponent } from '../shared/ui';
import { ModalComponent } from '../shared/modal';

@Component({
  selector: 'app-orders', imports: [StateComponent, PagerComponent, ModalComponent],
  template: `
  <div class="card">
    <div class="filters-row">
      <input type="search" placeholder="Search order number…" aria-label="Search order number" [value]="q()" (input)="onSearch($any($event.target).value)">
      <label>From <input type="date" [value]="from()" (change)="from.set($any($event.target).value); page.set(0)"></label>
      <label>To <input type="date" [value]="to()" (change)="to.set($any($event.target).value); page.set(0)"></label>
      <select aria-label="Status" [value]="status()" (change)="status.set($any($event.target).value); page.set(0)"><option value="">All statuses</option><option>Paid</option><option>Cancelled</option><option value="New">Open (New)</option></select>
      <select aria-label="Order type" [value]="type()" (change)="type.set($any($event.target).value); page.set(0)"><option value="">All order types</option>@for (t of types.data() ?? []; track t) { <option>{{ t }}</option> }</select>
      <select aria-label="Payment method" [value]="method()" (change)="method.set($any($event.target).value); page.set(0)"><option value="">All payment methods</option><option value="card">Card</option><option value="cash">Cash</option><option value="other">Other</option></select>
      <select aria-label="Sort" [value]="sort()" (change)="sort.set($any($event.target).value); page.set(0)"><option value="date:desc">Newest first</option><option value="date:asc">Oldest first</option><option value="amount:desc">Highest amount</option><option value="amount:asc">Lowest amount</option></select>
      <button class="btn" (click)="clear()">Reset</button><span class="grow"></span><button class="btn" (click)="export()">Export this page (CSV)</button>
    </div>
    <app-state [loading]="l.loading()" [error]="l.error()" [has]="!!l.data()" [empty]="!!l.data() && l.data()!.total === 0" emptyTitle="No orders match" emptyText="Try removing a filter or widening the date range." (retry)="l.reload()">
    @if (l.data(); as r) {
      <div class="tablewrap" style="max-height:none"><table><thead><tr><th>Order #</th><th>Date &amp; time</th><th>Type</th><th>Status</th><th>Items</th><th>Total</th><th>Payment</th><th>Card</th><th>Customer</th></tr></thead><tbody>
        @for (o of r.items; track o.gid) { <tr class="click" tabindex="0" (click)="open(o)" (keydown.enter)="open(o)">
          <td>{{ o.orderNo || '#' + o.gid }}</td><td>{{ dt(o.orderTs) }}</td><td>{{ o.orderType }}</td><td><span class="pill" [class]="'st-' + o.status">{{ o.status === 'New' ? 'Open' : o.status }}</span></td>
          <td>{{ n(o.items) }}</td><td><b>{{ m(o.total) }}</b></td><td>{{ o.paymentType || '–' }}</td><td>{{ o.cardType || '–' }}</td><td>{{ o.customer || '–' }}</td></tr> }
      </tbody></table></div>
      <app-pager [page]="page()" [size]="size()" [total]="r.total" (pageChange)="page.set($event)" (sizeChange)="size.set($event); page.set(0)" />
    }
    </app-state>
  </div>

  @if (sel(); as o) {
    <app-modal [title]="'Order ' + (o.orderNo || '#' + o.gid)" (closed)="sel.set(null)">
      @if (d.data(); as x) { @if (x.gid === o.gid) {
        <div class="kv">
          <div><small>Date &amp; time</small><b>{{ dt(x.orderTs) }}</b></div><div><small>Status</small><span class="pill" [class]="'st-' + x.status">{{ x.status === 'New' ? 'Open' : x.status }}</span></div>
          <div><small>Order type</small><b>{{ x.orderType }}</b>@if (x.info.orderTypeRaw !== x.orderType) { <small>stored as "{{ x.info.orderTypeRaw }}"</small> }</div><div><small>Guests / table</small><b>{{ x.info.guests ?? '–' }} / {{ x.info.tableNo || '–' }}</b></div>
          <div><small>Customer</small><b>{{ x.customer || '–' }}</b></div><div><small>Paid at</small><b>{{ x.info.paidTs ? dt(x.info.paidTs) : '–' }}</b></div>
          <div><small>Tax rate</small><b>{{ x.info.taxPercent ?? '–' }}%</b></div><div><small>Source</small><b>{{ x.info.source === 'POS' ? 'Live POS' : 'Workbook' }}{{ x.info.inHistoryTable ? ' · also in history table' : '' }}</b></div>
        </div>
        @if (x.status === 'Cancelled') { <div class="form-warn">This order was cancelled@if (x.info.voidReason) { (reason: {{ x.info.voidReason }}) }. It is not counted in sales.</div> }
        @if (x.status === 'New') { <div class="form-warn">This ticket is still open (never settled). It is not counted in sales.</div> }
        <h4>Items</h4>
        <div class="tablewrap" style="max-height:260px"><table><thead><tr><th>Item</th><th>Qty</th><th>Unit price</th><th>Amount</th><th>Status</th></tr></thead><tbody>
          @for (l of x.lines; track l.gid) { <tr [class.void]="l.status === 'Void'"><td>{{ l.name }}@if (l.comments) { <small style="color:var(--mut)"> — {{ l.comments }}</small> }</td><td>{{ n(l.qty) }}</td><td>{{ m(l.unitPrice) }}</td><td>{{ m(l.amount) }}</td><td>{{ l.status }}{{ l.voidReason ? ' (' + l.voidReason + ')' : '' }}</td></tr> }
          @empty { <tr><td colspan="5" class="empty">No item lines recorded</td></tr> }</tbody></table></div>
        <h4>Bill</h4>
        <div class="kv"><div><small>Gross items</small><b>{{ m(x.totals.grossItems ?? 0) }}</b></div><div><small>Discount</small><b>{{ m(x.info.discountAmount) }}{{ x.info.discountPercent ? ' (' + x.info.discountPercent + '%)' : '' }}</b></div>
          <div><small>Net (bill amount)</small><b>{{ m(x.totals.netSales ?? 0) }}</b></div><div><small>Tax</small><b>{{ m(x.totals.tax ?? 0) }}</b></div>
          <div><small>Coupons</small><b>{{ m(x.totals.coupons ?? 0) }}</b></div><div><small>Service charge</small><b>{{ m(x.totals.serviceCharge ?? 0) }}</b></div>
          <div><small>Billed total</small><b>{{ m(x.totals.billedTotal ?? 0) }}</b></div><div><small>Tips / gratuity</small><b>{{ m(x.totals.tips ?? 0) }}</b></div></div>
        <h4>Payments</h4>
        @for (b of x.bills; track b.gid) {
          <div class="sub">Bill {{ b.billNo ?? '–' }} · total {{ m(b.total) }}</div>
          <div class="tablewrap" style="max-height:200px"><table><thead><tr><th>Method</th><th>Card</th><th>Tendered</th><th>Change</th><th>Applied</th><th>Tip</th></tr></thead><tbody>
            @for (p of b.payments; track p.gid) { <tr><td>{{ p.paymentType }}</td><td>{{ p.cardType && p.cardType !== 'NULL' ? p.cardType : '–' }}</td><td>{{ m(p.amount) }}</td><td>{{ m(p.change) }}</td><td>{{ m(p.applied) }}</td><td>{{ m(p.tip) }}</td></tr> }
            @empty { <tr><td colspan="6" class="empty">No payment recorded</td></tr> }</tbody></table></div> }
        @empty { <p class="sub">No payment records for this order.</p> }
      } } @else if (d.error()) { <div class="form-error">{{ d.error() }}</div> } @else { <div class="skeleton" style="height:240px"></div> }
    </app-modal>
  }`
})
export class Orders {
  private api = inject(Api); private st = inject(Store);
  m = money; n = num; dt = niceDateTime;
  q = signal(''); from = signal(''); to = signal(''); status = signal(''); type = signal(''); method = signal(''); sort = signal('date:desc'); page = signal(0); size = signal(25);
  sel = signal<OrderRow | null>(null); private timer?: ReturnType<typeof setTimeout>;
  types = query(() => this.api.get<string[]>('/api/orders/types'));
  l = query(() => { this.st.dataTick(); const [s, dir] = this.sort().split(':'); return this.api.get<Page<OrderRow>>('/api/orders', { q: this.q(), from: this.from(), to: this.to(), status: this.status(), type: this.type(), method: this.method(), sort: s, dir, page: this.page(), size: this.size() }); });
  d = query(async () => { const o = this.sel(); return o ? this.api.get<OrderDetail>('/api/orders/' + o.gid) : null; });
  constructor() { effect(() => { this.st.importTick(); }); }
  onSearch(v: string) { clearTimeout(this.timer); this.timer = setTimeout(() => { this.q.set(v); this.page.set(0); }, 300); }
  open(o: OrderRow) { this.sel.set(o); }
  clear() { this.q.set(''); this.from.set(''); this.to.set(''); this.status.set(''); this.type.set(''); this.method.set(''); this.sort.set('date:desc'); this.page.set(0); }
  export() { const r = this.l.data()?.items ?? []; download('orders', [['Order #', 'Time', 'Type', 'Status', 'Items', 'Total', 'Payment', 'Card'], ...r.map(o => [o.orderNo, o.orderTs, o.orderType, o.status, o.items, o.total, o.paymentType, o.cardType])]); }
}
