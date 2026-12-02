import { Component, computed, effect, inject, signal } from '@angular/core';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { toSignal } from '@angular/core/rxjs-interop';
import { filter, map } from 'rxjs';
import { PAGES } from './app.routes';
import { Auth } from './core/auth';
import { DataService } from './core/data.service';
import { PRESETS, Preset, Store } from './core/store';
import { niceDate } from './core/fmt';
import { ToastsComponent } from './shared/toast';
import { ConfirmComponent } from './shared/confirm';

@Component({
  selector: 'app-root', imports: [RouterOutlet, RouterLink, RouterLinkActive, ToastsComponent, ConfirmComponent],
  template: `
@if (auth.loggedIn()) {
<div class="shell">
  <aside class="side" [class.open]="open()">
    <div class="brand">
      <span class="logo" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 2c1 3.5 4.5 5 4.5 9a4.5 4.5 0 0 1-9 0c0-1.7.8-2.9 1.7-4C10 8.5 11.2 7 12 2Z"/><path d="M12 22c-3.3 0-6-1.6-6-3.5S8.7 15 12 15s6 1.6 6 3.5-2.7 3.5-6 3.5Z" opacity=".7"/></svg></span>
      <div><b>Tandoor House</b><small>Merchant Dashboard</small></div>
    </div>
    <nav aria-label="Main">
      @for (g of groups; track g) {
        <div class="navhead">{{ g }}</div>
        @for (p of pagesOf(g); track p.path) { <a [routerLink]="['/', p.path]" routerLinkActive="on"><i>{{ p.icon }}</i>{{ p.title }}</a> }
      }
    </nav>
    <div class="side-foot">
      <div class="livebar" [class.on]="s.live()" [title]="s.live() ? 'Receiving live updates' : 'Live updates are reconnecting'"><span class="dot"></span>{{ s.live() ? 'Live updates on' : 'Reconnecting…' }}</div>
      @if (s.meta(); as m) { @if (!m.empty) { <div>Data through<br><b style="color:#fff">{{ nice(m.lastOrderDate) }}</b></div> } }
      <div class="who" [title]="auth.email()">{{ auth.email() }}</div>
      <div class="foot-btns"><button class="ghost" (click)="s.toggleTheme()" title="Toggle dark mode">◐ Theme</button><button class="ghost" (click)="auth.logout()">Sign out</button></div>
    </div>
  </aside>
  <div class="scrim" [class.on]="open()" (click)="open.set(false)"></div>
  <main class="main">
    <header class="top">
      <button class="burger" (click)="open.set(!open())" aria-label="Menu">☰</button>
      <div class="title"><h1>{{ page().title }}</h1><p>{{ page().sub }}@if (page().range) { · <b>{{ s.label() }}</b> }</p></div>
      @if (page().range) {
        <div class="filters">
          <div class="seg" role="group" aria-label="Date range">@for (p of presets; track p[0]) { <button [class.on]="s.preset() === p[0]" (click)="pick(p[0])">{{ p[1] }}</button> }</div>
          @if (s.preset() === 'custom') {
            <label class="dates"><input type="date" aria-label="From" [value]="s.customFrom()" [min]="s.meta()?.firstOrderDate ?? ''" (change)="s.setCustom($any($event.target).value, s.customTo())">
              <span>→</span><input type="date" aria-label="To" [value]="s.customTo()" (change)="s.setCustom(s.customFrom(), $any($event.target).value)"></label>
          }
        </div>
      }
    </header>
    @if (s.meta()?.empty && page().range) {
      <div class="card empty-state"><h3>No sales data yet</h3><p class="sub">Import the POS workbook to fill the dashboard.</p><a class="btn primary" routerLink="/imports">Go to Data Import</a></div>
    } @else { <router-outlet /> }
    <footer class="foot">All amounts in USD · Sales count <b>Paid</b> orders only · <a routerLink="/definitions">How every figure is calculated</a></footer>
  </main>
</div>
} @else { <router-outlet /> }
<app-toasts /><app-confirm />`
})
export class App {
  s = inject(Store); auth = inject(Auth); data = inject(DataService); private router = inject(Router);
  presets = PRESETS; open = signal(false); nice = niceDate;
  groups = ['Insights', 'Operations', 'Data'];
  pagesOf = (g: string) => PAGES.filter(p => p.group === g);
  private url = toSignal(this.router.events.pipe(filter(e => e instanceof NavigationEnd), map(() => this.router.url)), { initialValue: this.router.url });
  page = computed(() => PAGES.find(p => this.url().split('?')[0].endsWith('/' + p.path)) ?? PAGES[0]);
  constructor() {
    effect(() => { document.documentElement.dataset['theme'] = this.s.theme(); });
    effect(() => { this.url(); this.open.set(false); });
    effect(() => { document.title = this.auth.loggedIn() ? `${this.page().title} · Tandoor House` : 'Sign in · Tandoor House'; });
  }
  pick(p: Preset) {
    if (p === 'custom' && !this.s.customFrom()) { const r = this.s.range(); this.s.setCustom(r.from || this.s.meta()?.firstOrderDate || '', r.to || this.s.today()); } else this.s.preset.set(p);
  }
}
