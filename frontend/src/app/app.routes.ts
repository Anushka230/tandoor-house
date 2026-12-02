import { Routes } from '@angular/router';
import { authGuard, loginGuard } from './core/auth';

export interface PageMeta { path: string; icon: string; title: string; sub: string; group: 'Insights' | 'Operations' | 'Data'; /** shows the global date filter */ range: boolean }
export const PAGES: PageMeta[] = [
  { path: 'overview', icon: '▦', title: 'Overview', sub: 'How the restaurant is performing', group: 'Insights', range: true },
  { path: 'sales', icon: '↗', title: 'Sales Analytics', sub: 'Revenue, orders, discounts, tax and tips', group: 'Insights', range: true },
  { path: 'products', icon: '☰', title: 'Menu & Products', sub: 'What sells and what does not', group: 'Insights', range: true },
  { path: 'payments', icon: '$', title: 'Payments', sub: 'Tender mix, tips and transactions', group: 'Insights', range: true },
  { path: 'customers', icon: '☺', title: 'Customers', sub: 'Repeat guests and top spenders', group: 'Insights', range: true },
  { path: 'performance', icon: '◷', title: 'Trading Performance', sub: 'Peak hours, busiest days, weekday vs weekend', group: 'Insights', range: true },
  { path: 'orders', icon: '☷', title: 'Orders', sub: 'Every transaction with its items and payments', group: 'Operations', range: false },
  { path: 'assistant', icon: '✦', title: 'Ask the Business', sub: 'Plain-English questions answered from your data', group: 'Operations', range: false },
  { path: 'imports', icon: '⇪', title: 'Data Import', sub: 'Excel workbook import and reconciliation', group: 'Data', range: false },
  { path: 'pos', icon: '⟳', title: 'POS Sync', sub: 'Live synchronisation with the Windows POS', group: 'Data', range: false },
  { path: 'definitions', icon: 'ⓘ', title: 'Definitions', sub: 'How every figure is calculated', group: 'Data', range: false },
];

export const routes: Routes = [
  { path: 'login', canActivate: [loginGuard], loadComponent: () => import('./pages/login').then(m => m.Login) },
  {
    path: '', canActivateChild: [authGuard], children: [
      { path: '', pathMatch: 'full', redirectTo: 'overview' },
      { path: 'overview', loadComponent: () => import('./pages/overview').then(m => m.Overview) },
      { path: 'sales', loadComponent: () => import('./pages/sales').then(m => m.Sales) },
      { path: 'products', loadComponent: () => import('./pages/products').then(m => m.Products) },
      { path: 'payments', loadComponent: () => import('./pages/payments').then(m => m.Payments) },
      { path: 'customers', loadComponent: () => import('./pages/customers').then(m => m.Customers) },
      { path: 'performance', loadComponent: () => import('./pages/performance').then(m => m.PerformancePage) },
      { path: 'orders', loadComponent: () => import('./pages/orders').then(m => m.Orders) },
      { path: 'assistant', loadComponent: () => import('./pages/assistant').then(m => m.Assistant) },
      { path: 'imports', loadComponent: () => import('./pages/imports').then(m => m.Imports) },
      { path: 'pos', loadComponent: () => import('./pages/pos').then(m => m.Pos) },
      { path: 'definitions', loadComponent: () => import('./pages/definitions').then(m => m.Definitions) },
    ]
  },
  { path: '**', redirectTo: 'overview' },
];
