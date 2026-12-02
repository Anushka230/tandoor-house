import { ChartConfiguration, ChartDataset } from 'chart.js';
import { compact, money, money0, num, pct } from '../core/fmt';

/** Tandoor House palette: chili red, saffron, herb green, teal, plum, clay, slate. Works on both the light and the dark theme. */
export const PAL = ['#b5301f', '#e0a526', '#2f7d52', '#2a7f8e', '#7a4a7e', '#c9804f', '#6b7280', '#8a5a2b'];
const line = () => getComputedStyle(document.documentElement).getPropertyValue('--line').trim();
const card = () => getComputedStyle(document.documentElement).getPropertyValue('--card').trim();

const yMoney = (): object => ({ ticks: { callback: (v: number | string) => compact(Number(v)) }, grid: { color: line() }, border: { display: false }, beginAtZero: true });
const yNum = (): object => ({ ticks: { callback: (v: number | string) => num(Number(v)) }, grid: { color: line() }, border: { display: false }, beginAtZero: true });
const xClean = (): object => ({ grid: { display: false }, border: { display: false }, ticks: { maxTicksLimit: 14, maxRotation: 0, autoSkip: true } });

type Fmt = 'money' | 'num';
const axis = (f: Fmt) => f === 'money' ? yMoney() : yNum();
const tip = (f: Fmt) => ({ callbacks: { label: (c: { dataset: { label?: string }; parsed: { x: number | null; y: number | null } }) => ` ${c.dataset.label ?? ''}: ${f === 'money' ? money(c.parsed.y ?? c.parsed.x) : num(c.parsed.y ?? c.parsed.x)}` } });

export interface Series { label: string; data: (number | null)[]; color?: string; type?: 'line' | 'bar'; axis?: 'y' | 'y2'; dashed?: boolean; fill?: boolean }

/** Multi-series line / bar chart over shared labels. */
export function lineChart(labels: string[], series: Series[], f: Fmt = 'money'): ChartConfiguration {
  const hasY2 = series.some(s => s.axis === 'y2');
  return {
    type: 'line',
    data: { labels, datasets: series.map((s, i): ChartDataset => ({
      type: s.type ?? 'line', label: s.label, data: s.data as number[], borderColor: s.color ?? PAL[i % PAL.length], backgroundColor: s.type === 'bar' ? (s.color ?? PAL[i % PAL.length]) + 'cc' : (s.color ?? PAL[i % PAL.length]) + '22',
      borderWidth: 2.2, tension: .3, pointRadius: labels.length > 60 ? 0 : 2.5, pointHoverRadius: 5, fill: s.fill ?? false, borderDash: s.dashed ? [6, 4] : [], yAxisID: s.axis ?? 'y', borderRadius: 4, spanGaps: false,
    }) as ChartDataset) },
    options: { interaction: { mode: 'index', intersect: false }, plugins: { legend: { display: series.length > 1, position: 'bottom' }, tooltip: tip(f) },
      scales: { x: xClean(), y: axis(f), ...(hasY2 ? { y2: { position: 'right', grid: { display: false }, border: { display: false }, beginAtZero: true, ticks: { callback: (v: number | string) => num(Number(v)) } } } : {}) } as never }
  };
}

export function barChart(labels: string[], series: Series[], f: Fmt = 'money', opts: { horizontal?: boolean; stacked?: boolean } = {}): ChartConfiguration {
  const h = !!opts.horizontal;
  return {
    type: 'bar',
    data: { labels, datasets: series.map((s, i) => ({ label: s.label, data: s.data as number[], backgroundColor: s.color ?? PAL[i % PAL.length], borderRadius: 5, barThickness: h ? 16 : undefined, maxBarThickness: 38 })) },
    options: { indexAxis: h ? 'y' : 'x', interaction: { mode: 'index', intersect: false }, plugins: { legend: { display: series.length > 1, position: 'bottom' }, tooltip: tip(f) },
      scales: { x: h ? { ...(axis(f) as object), stacked: opts.stacked } : { ...(xClean() as object), stacked: opts.stacked }, y: h ? { grid: { display: false }, border: { display: false }, stacked: opts.stacked } : { ...(axis(f) as object), stacked: opts.stacked } } as never }
  };
}

export function donut(labels: string[], data: number[], f: Fmt = 'money', colors: string[] = PAL): ChartConfiguration {
  return {
    type: 'doughnut',
    data: { labels, datasets: [{ data, backgroundColor: colors, borderWidth: 2, borderColor: card(), hoverOffset: 6 }] },
    options: { cutout: '64%', plugins: { legend: { position: 'right' }, tooltip: { callbacks: { label: (c: { label: string; parsed: number; dataset: { data: number[] } }) => {
      const t = c.dataset.data.reduce((a, b) => a + b, 0); return ` ${c.label}: ${f === 'money' ? money0(c.parsed) : num(c.parsed)} (${pct(t ? c.parsed / t : 0)})`; } } } } } as never
  };
}
