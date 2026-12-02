const usd = new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' });
const usd0 = new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD', maximumFractionDigits: 0 });
const int = new Intl.NumberFormat('en-US', { maximumFractionDigits: 0 });
const dec1 = new Intl.NumberFormat('en-US', { maximumFractionDigits: 1 });
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
export const DOW = ['', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
export const DOW_LONG = ['', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];

export const money = (n: number | null | undefined) => usd.format(n ?? 0);
export const money0 = (n: number | null | undefined) => usd0.format(n ?? 0);
export const num = (n: number | null | undefined) => int.format(n ?? 0);
export const num1 = (n: number | null | undefined) => dec1.format(n ?? 0);
export const compact = (n: number) => Math.abs(n) >= 1e6 ? '$' + (n / 1e6).toFixed(1) + 'M' : Math.abs(n) >= 1e3 ? '$' + (n / 1e3).toFixed(n >= 1e4 ? 0 : 1) + 'k' : '$' + n.toFixed(0);
export const pct = (n: number, d = 1) => (n * 100).toFixed(d) + '%';
export const share = (part: number, whole: number) => whole > 0 ? pct(part / whole) : '–';

/** 2026-12-03 -> "Dec 3, 2026" (no Date object: no time-zone shift). */
export function niceDate(iso: string | null | undefined): string {
  if (!iso) return '–';
  const [y, m, d] = iso.slice(0, 10).split('-').map(Number);
  return `${MONTHS[m - 1]} ${d}, ${y}`;
}
export function niceDateTime(iso: string | null | undefined): string {
  if (!iso) return '–';
  const t = iso.slice(11, 16);
  if (!t) return niceDate(iso);
  const h = Number(t.slice(0, 2));
  return `${niceDate(iso)} · ${h % 12 === 0 ? 12 : h % 12}:${t.slice(3)} ${h < 12 ? 'AM' : 'PM'}`;
}
export function hourLabel(h: number): string { const x = h % 12 === 0 ? 12 : h % 12; return `${x} ${h < 12 ? 'AM' : 'PM'}`; }
/** Bucket label for the trend charts. */
export function periodLabel(iso: string, g: string): string {
  const [y, m, d] = iso.split('-').map(Number);
  if (g === 'year') return String(y);
  if (g === 'month') return `${MONTHS[m - 1]} ${String(y).slice(2)}`;
  return `${MONTHS[m - 1]} ${d}`;
}
export const ymd = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
export function addDays(iso: string, n: number): string { const [y, m, d] = iso.split('-').map(Number); return ymd(new Date(y, m - 1, d + n)); }
export function delta(cur: number, prev: number | null | undefined): number | null { return prev && prev > 0 ? (cur - prev) / prev : null; }
export const cap = (s: string) => s ? s[0].toUpperCase() + s.slice(1) : s;
export function download(name: string, rows: (string | number | null)[][]) {
  const q = (v: unknown) => `"${String(v ?? '').replace(/"/g, '""')}"`;
  const a = document.createElement('a');
  a.href = URL.createObjectURL(new Blob([rows.map(r => r.map(q).join(',')).join('\n')], { type: 'text/csv' }));
  a.download = name + '.csv'; a.click();
}
