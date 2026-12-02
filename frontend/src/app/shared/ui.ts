import { Component, computed, input, output } from '@angular/core';
import { NgClass } from '@angular/common';
import { pct } from '../core/fmt';

/** KPI tile with an optional change versus the previous period. */
@Component({
  selector: 'app-kpi', imports: [NgClass],
  template: `<div class="card kpi" [ngClass]="accent()">
    <div class="lbl">{{ label() }}</div><div class="val">{{ value() }}</div>
    @if (change() !== undefined) {
      @if (change() === null) { <div><span class="delta flat">No prior-period data</span></div> }
      @else { <div><span class="delta" [ngClass]="cls()">{{ change()! >= 0 ? '▲' : '▼' }} {{ abs() }}</span> <small>vs previous period</small></div> }
    }
    @if (note()) { <small>{{ note() }}</small> }
  </div>`
})
export class KpiComponent {
  label = input.required<string>(); value = input.required<string>(); note = input('');
  accent = input('k1'); invert = input(false);
  /** undefined = hide the comparison, null = no previous data, number = relative change. */
  change = input<number | null | undefined>(undefined);
  abs = computed(() => pct(Math.abs(this.change() ?? 0)));
  cls = computed(() => { const c = this.change() ?? 0; return Math.abs(c) < .0005 ? 'flat' : (this.invert() ? c < 0 : c > 0) ? 'up' : 'down'; });
}

/** Segmented toggle. */
@Component({
  selector: 'app-seg', imports: [NgClass],
  template: `<div class="seg" role="group">@for (o of options(); track o[0]) { <button [ngClass]="{on: o[0] === value()}" (click)="changed.emit(o[0])">{{ o[1] }}</button> }</div>`
})
export class SegComponent { options = input.required<[string, string][]>(); value = input.required<string>(); changed = output<string>(); }

/** Loading skeleton / error / empty wrapper. Content is shown (dimmed while refreshing) as soon as data exists. */
@Component({
  selector: 'app-state',
  template: `
    @if (error() && !has()) {
      <div class="card empty-state" role="alert"><h3>We couldn't load this</h3><p class="sub">{{ error() }}</p><button class="btn primary" (click)="retry.emit()">Try again</button></div>
    } @else if (loading() && !has()) {
      <div class="kpi-grid" aria-busy="true" aria-label="Loading">@for (i of [1,2,3,4]; track i) { <div class="card skeleton skel-row"></div> }</div>
      <div class="grid" style="margin-top:16px"><div class="card skeleton c8" style="height:320px"></div><div class="card skeleton c4" style="height:320px"></div></div>
    } @else if (has() && empty()) {
      <div class="card empty-state"><h3>{{ emptyTitle() }}</h3><p class="sub">{{ emptyText() }}</p><ng-content select="[empty]" /></div>
    } @else {
      @if (error()) { <div class="form-error" role="alert">{{ error() }} <button class="btn" (click)="retry.emit()">Retry</button></div> }
      <div [class.dim]="loading()"><ng-content /></div>
    }`
})
export class StateComponent {
  loading = input(false); error = input(''); has = input(false);
  empty = input(false); emptyTitle = input('No data for this period'); emptyText = input('Choose another date range, or select "All time".');
  retry = output<void>();
}

/** Page navigation for server-side pagination. */
@Component({
  selector: 'app-pager',
  template: `<div class="pager">
    <span>{{ from() }}–{{ to() }} of {{ total() }}</span>
    <select (change)="sizeChange.emit(+$any($event.target).value)" aria-label="Rows per page">@for (s of sizes; track s) { <option [value]="s" [selected]="s === size()">{{ s }} / page</option> }</select>
    <button class="btn" (click)="pageChange.emit(page() - 1)" [disabled]="page() <= 0">‹ Prev</button>
    <button class="btn" (click)="pageChange.emit(page() + 1)" [disabled]="to() >= total()">Next ›</button></div>`
})
export class PagerComponent {
  page = input.required<number>(); size = input.required<number>(); total = input.required<number>();
  pageChange = output<number>(); sizeChange = output<number>(); sizes = [10, 25, 50, 100];
  from = computed(() => this.total() === 0 ? 0 : this.page() * this.size() + 1);
  to = computed(() => Math.min(this.total(), (this.page() + 1) * this.size()));
}
