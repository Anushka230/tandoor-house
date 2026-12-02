import { Component, ElementRef, OnDestroy, effect, inject, input, viewChild } from '@angular/core';
import { Chart, ChartConfiguration, registerables } from 'chart.js';
import { Store } from '../core/store';

Chart.register(...registerables);
const css = (n: string) => getComputedStyle(document.documentElement).getPropertyValue(n).trim();

/** Thin wrapper: (re)builds a Chart.js chart whenever the config or the theme changes. */
@Component({
  selector: 'app-chart',
  template: '<canvas #c role="img" [attr.aria-label]="label()"></canvas>',
  styles: [':host{display:block;position:relative;height:100%;width:100%}']
})
export class ChartComponent implements OnDestroy {
  config = input.required<ChartConfiguration>();
  label = input('Chart');
  private canvas = viewChild.required<ElementRef<HTMLCanvasElement>>('c');
  private store = inject(Store);
  private chart?: Chart;

  constructor() {
    effect(() => {
      const cfg = this.config(); this.store.theme();
      this.chart?.destroy();
      queueMicrotask(() => {
        const d = Chart.defaults;
        d.font.family = getComputedStyle(document.body).fontFamily; d.font.size = 12;
        d.color = css('--mut'); d.borderColor = css('--line'); d.maintainAspectRatio = false;
        d.plugins.legend.labels.usePointStyle = true; d.plugins.legend.labels.boxWidth = 8;
        d.plugins.tooltip.padding = 10; d.plugins.tooltip.backgroundColor = 'rgba(36,25,21,.95)'; d.plugins.tooltip.cornerRadius = 8;
        this.chart = new Chart(this.canvas().nativeElement, { ...cfg, data: { ...cfg.data, datasets: cfg.data.datasets.map(x => ({ ...x })) } });
      });
    });
  }
  ngOnDestroy() { this.chart?.destroy(); }
}
