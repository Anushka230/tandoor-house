import { Component, effect, inject, signal } from '@angular/core';
import { HttpEventType } from '@angular/common/http';
import { DatePipe, NgClass } from '@angular/common';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { query } from '../core/query';
import { ImportDetail, ImportRow } from '../core/models';
import { num } from '../core/fmt';
import { Toasts } from '../shared/toast';
import { StateComponent } from '../shared/ui';
import { ModalComponent } from '../shared/modal';

const LABEL: Record<string, string> = { UPLOADED: 'Uploaded', PROCESSING: 'Processing', COMPLETED: 'Completed', COMPLETED_WITH_WARNINGS: 'Completed with warnings', FAILED: 'Failed' };
const size = (b: number) => b > 1048576 ? (b / 1048576).toFixed(1) + ' MB' : Math.max(1, Math.round(b / 1024)) + ' KB';

@Component({
  selector: 'app-imports', imports: [DatePipe, NgClass, StateComponent, ModalComponent],
  template: `
  <div class="grid">
    <div class="card c7">
      <h3>Import the POS workbook</h3>
      <div class="sub">Reads all six sheets (TH_Tblfgitems, TH_TblSaleOrderHeader, …HeaderOld, …Detail, …PaymentHeader, …PaymentDetail). Rows are matched by their own POS ids: re-importing the same or a newer export adds and updates rows but never deletes history or duplicates a transaction.</div>
      <label class="drop" [class.over]="over()" (dragover)="$event.preventDefault(); over.set(true)" (dragleave)="over.set(false)" (drop)="onDrop($event)">
        <input type="file" accept=".xlsx" hidden (change)="pick($event)" [disabled]="busy()">
        <span class="ico">⇪</span><b>Drag &amp; drop the .xlsx here, or click to browse</b><span>One workbook at a time · up to 300 MB · processed in one database transaction</span>
      </label>
      @if (file(); as f) {
        <ul class="queue"><li><div class="qmain"><b>{{ f.name }}</b><small>{{ fmt(f.size) }}</small>
          @if (busy()) { <div class="bar"><i [style.width.%]="progress()"></i></div> }</div>
          <button class="btn primary" (click)="upload()" [disabled]="busy()">{{ busy() ? 'Uploading ' + progress() + '%…' : 'Import' }}</button>
          @if (!busy()) { <button class="btn" (click)="file.set(null)" aria-label="Remove">✕</button> }</li></ul>
      }
      @if (error()) { <div class="form-error" role="alert">{{ error() }}</div> }
    </div>
    <div class="card c5"><h3>What happens to the data</h3>
      <ul class="insights" style="margin-top:8px">
        <li><em>①</em><span>The file is streamed to disk (never loaded into memory) and read sheet by sheet, in dependency order.</span></li>
        <li><em>②</em><span>Every row is checked; rows whose order or payment header does not exist are <b>rejected and listed</b>, never silently dropped.</span></li>
        <li><em>③</em><span><b>HeaderOld</b> is merged into the orders by GID: nothing is counted twice; the more specific void reason from the old table replaces a generic "Other".</span></li>
        <li><em>④</em><span>Everything is saved in <b>one transaction</b>, then a reconciliation compares the file's totals with the database.</span></li>
      </ul></div>
  </div>

  <h2 class="section">Import history</h2>
  <div class="card">
    <app-state [loading]="h.loading()" [error]="h.error()" [has]="!!h.data()" [empty]="!!h.data() && h.data()!.length === 0" emptyTitle="No imports yet" emptyText="Upload the POS workbook above to fill the dashboard." (retry)="h.reload()">
    @if (h.data(); as rows) {
      <div class="tablewrap" style="max-height:none"><table><thead><tr><th>File</th><th>Uploaded</th><th>Status</th><th>Rows read</th><th>New</th><th>Updated</th><th>Unchanged</th><th>Rejected / duplicate</th><th></th></tr></thead><tbody>
        @for (r of rows; track r.id) { <tr>
          <td class="left">{{ r.fileName }}<br><small style="color:var(--mut)">{{ fmt(r.sizeBytes) }}</small></td><td>{{ r.uploadedAt | date: 'MMM d, y · h:mm a' }}</td>
          <td><span class="pill" [ngClass]="'up-' + r.status">{{ label(r.status) }}</span>@if (r.message && r.status !== 'COMPLETED') { <br><small [class.err]="r.status === 'FAILED'" style="color:var(--mut)">{{ r.message }}</small> }</td>
          <td>{{ n(r.rowsRead) }}</td><td>{{ n(r.inserted) }}</td><td>{{ n(r.updated) }}</td><td>{{ n(r.unchanged) }}</td><td>{{ n(r.rejected) }}</td>
          <td><button class="btn" (click)="show(r)" [disabled]="r.status === 'UPLOADED' || r.status === 'PROCESSING'">Report</button>@if (r.retryable) { <button class="btn" (click)="retry(r)">Retry</button> }</td></tr> }
      </tbody></table></div>
    }
    </app-state>
  </div>

  @if (sel(); as s) {
    <app-modal [title]="'Import report · ' + s.fileName" (closed)="sel.set(null)">
      @if (detail.data(); as d) { @if (d.id === s.id) {
        <p class="sub">{{ d.message }}</p>
        @if (d.report; as rep) {
          <div [class]="rep.allMatch ? 'note' : 'form-warn'">{{ rep.allMatch ? '✔ Reconciled: every sheet\\'s row count and money totals read from the file equal what the database now holds.' : '⚠ One or more sheets differ from the database. See the rows marked below.' }}</div>
          <h4>Reconciliation: workbook vs database</h4>
          <div class="tablewrap" style="max-height:none"><table class="recon"><thead><tr><th>Sheet</th><th>Rows in file</th><th>Accepted</th><th>Rejected / dup.</th><th>In database</th><th>Checked sums (file → database)</th><th>Match</th></tr></thead><tbody>
            @for (x of rep.sheets; track x.sheet) { <tr><td class="left mono">{{ x.sheet }}</td>
              @if (x.found && x.source && x.database) {
                <td>{{ n(x.source.rowsRead) }}</td><td>{{ n(x.source.accepted) }}</td><td>{{ n(x.source.rejected + x.source.duplicateGids) }}</td><td>{{ n(x.database.rows) }}</td>
                <td class="left mono">@for (k of keys(x.source.sums); track k) { {{ k }}: {{ x.source.sums[k] }} → {{ x.database.sums[k] }}<br> }@if (x.source.details) { @for (k of keys(x.source.details); track k) { <small style="color:var(--mut)">{{ k }} = {{ x.source.details[k] }}</small><br> } }</td>
                <td [class]="x.match ? 'ok' : 'err'">{{ x.match ? '✔' : '✘' }}</td>
              } @else { <td colspan="6" class="left" style="color:var(--mut)">Sheet not in this file</td> } </tr> }
          </tbody></table></div>
          <div class="note">{{ rep.note }}</div>
        }
        <h4>Rows per sheet</h4>
        <div class="tablewrap" style="max-height:260px"><table><thead><tr><th>Sheet</th><th>Read</th><th>New</th><th>Updated</th><th>Unchanged</th><th>Rejected / dup.</th><th>Notes</th></tr></thead><tbody>
          @for (x of d.sheets; track x.sheet) { <tr><td class="left mono">{{ x.sheet }}</td><td>{{ n(x.rowsRead) }}</td><td>{{ n(x.inserted) }}</td><td>{{ n(x.updated) }}</td><td>{{ n(x.unchanged) }}</td><td>{{ n(x.rejected) }}</td><td class="left">{{ x.note }}</td></tr> }</tbody></table></div>
        @if (d.rejects.length) {
          <h4>Rejected rows <small style="color:var(--mut)">(first {{ d.rejects.length }})</small></h4>
          <div class="tablewrap" style="max-height:200px"><table><thead><tr><th>Sheet</th><th>GID</th><th>Reason</th></tr></thead><tbody>@for (x of d.rejects; track $index) { <tr><td class="left mono">{{ x.sheet }}</td><td>{{ x.gid }}</td><td class="left">{{ x.reason }}</td></tr> }</tbody></table></div> }
      } } @else if (detail.error()) { <div class="form-error">{{ detail.error() }}</div> } @else { <div class="skeleton" style="height:220px"></div> }
    </app-modal>
  }`
})
export class Imports {
  private api = inject(Api); private st = inject(Store); private toasts = inject(Toasts);
  n = num; fmt = size; label = (s: string) => LABEL[s] ?? s;
  over = signal(false); file = signal<File | null>(null); busy = signal(false); progress = signal(0); error = signal('');
  sel = signal<ImportRow | null>(null);
  h = query(() => { this.st.importTick(); return this.api.get<ImportRow[]>('/api/imports'); });
  detail = query(async () => { this.st.importTick(); const s = this.sel(); return s ? this.api.get<ImportDetail>('/api/imports/' + s.id) : null; });
  keys = (o: Record<string, unknown>) => Object.keys(o);
  constructor() { effect(() => { this.st.dataTick(); }); }

  onDrop(e: DragEvent) { e.preventDefault(); this.over.set(false); this.take(e.dataTransfer?.files?.[0]); }
  pick(e: Event) { const i = e.target as HTMLInputElement; this.take(i.files?.[0]); i.value = ''; }
  private take(f?: File) {
    this.error.set('');
    if (!f) return;
    if (!/\.xlsx$/i.test(f.name)) { this.error.set('Only Excel .xlsx workbooks can be imported.'); return; }
    this.file.set(f);
  }
  upload() {
    const f = this.file(); if (!f || this.busy()) return;
    const fd = new FormData(); fd.append('file', f, f.name);
    this.busy.set(true); this.progress.set(0); this.error.set('');
    this.api.client.post(this.api.endpoint('/api/imports'), fd, { reportProgress: true, observe: 'events' }).subscribe({
      next: ev => { if (ev.type === HttpEventType.UploadProgress && ev.total) this.progress.set(Math.round(ev.loaded * 100 / ev.total)); if (ev.type === HttpEventType.Response) { this.busy.set(false); this.file.set(null); this.toasts.ok('Upload received. Importing in the background…'); this.h.reload(); } },
      error: e => { this.busy.set(false); this.error.set(Api.message(e, 'The upload failed.')); }
    });
  }
  show(r: ImportRow) { this.sel.set(r); }
  async retry(r: ImportRow) { try { await this.api.post('/api/imports/' + r.id + '/retry'); this.toasts.ok('Retrying the import…'); this.h.reload(); } catch (e) { this.toasts.error(Api.message(e)); } }
}
