import { Component, ElementRef, inject, signal, viewChild } from '@angular/core';
import { Api } from '../core/api';
import { AssistantReply } from '../core/models';
import { query } from '../core/query';

interface Turn { q: string; a?: AssistantReply; error?: string }

/** Plain-English questions. Answers come from fixed SQL queries on the live database: nothing is estimated or generated. */
@Component({
  selector: 'app-assistant',
  template: `
  <div class="note"><b>How this works:</b> your question is matched to one of a fixed set of questions and answered with an exact database query (the same numbers as the dashboard). If it does not recognise a question, it says so instead of guessing.</div>
  <div class="chat" aria-live="polite">
    @if (!turns().length) {
      <div class="card"><h3>Try asking</h3><div class="sub">Click a question or type your own below</div>
        <div class="chips">@for (e of (examples.data() ?? []); track e) { <button class="chip" (click)="ask(e)">{{ e }}</button> }</div></div>
    }
    @for (t of turns(); track $index) {
      <div class="bubble q">{{ t.q }}</div>
      @if (t.a; as a) {
        <div class="bubble a"><h4>{{ a.title }}</h4><div>{{ a.answer }}</div>
          @if (a.table; as tb) { <div class="tablewrap" style="margin-top:10px;max-height:340px"><table><thead><tr>@for (c of tb.columns; track c) { <th class="nosort">{{ c }}</th> }</tr></thead><tbody>
            @for (r of tb.rows; track $index) { <tr>@for (c of r; track $index) { <td>{{ c }}</td> }</tr> }</tbody></table></div> }
          @if (a.suggestions) { <div class="chips" style="margin-top:10px">@for (s of a.suggestions; track s) { <button class="chip" (click)="ask(s)">{{ s }}</button> }</div> }
        </div>
      } @else if (t.error) { <div class="bubble a"><span class="err">{{ t.error }}</span></div> }
      @else { <div class="bubble a"><div class="skeleton" style="height:18px;width:220px"></div></div> }
    }
  </div>
  <form class="ask" style="margin-top:16px;position:sticky;bottom:12px" (submit)="submit($event)">
    <input #box name="q" autocomplete="off" maxlength="300" placeholder="Ask about sales, orders, products, payments…" aria-label="Your question" [value]="text()" (input)="text.set($any($event.target).value)">
    <button class="btn primary" type="submit" [disabled]="busy() || !text().trim()">{{ busy() ? 'Thinking…' : 'Ask' }}</button>
  </form>`
})
export class Assistant {
  private api = inject(Api);
  examples = query(() => this.api.get<string[]>('/api/assistant/examples'));
  turns = signal<Turn[]>([]); text = signal(''); busy = signal(false);
  box = viewChild<ElementRef<HTMLInputElement>>('box');

  submit(e: Event) { e.preventDefault(); this.ask(this.text()); }
  async ask(q: string) {
    q = q.trim(); if (!q || this.busy()) return;
    this.busy.set(true); this.text.set('');
    const i = this.turns().length; this.turns.update(t => [...t, { q }]);
    try { const a = await this.api.post<AssistantReply>('/api/assistant', { question: q }); this.turns.update(t => t.map((x, k) => k === i ? { ...x, a } : x)); }
    catch (err) { this.turns.update(t => t.map((x, k) => k === i ? { ...x, error: Api.message(err, 'Could not answer that.') } : x)); }
    finally { this.busy.set(false); setTimeout(() => this.box()?.nativeElement.focus(), 0); }
  }
}
