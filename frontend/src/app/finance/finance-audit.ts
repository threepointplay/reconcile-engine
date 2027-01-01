import { PaymentHistory } from './payment-review';
import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';

import { messageFor, Page } from '../shared/api';
import { LabelPipe, MinorPipe, Pagination } from '../shared/presentation';
import {
  AllocationContext,
  balanceConflict,
  BalancePreview,
  MatchRun,
  ImportBatch,
  Decision,
  FinanceApi,
  RequestKey,
  Settlement,
  workspaceId,
} from './finance-api';
import { FinanceChanges, FinanceLines } from './finance-tables';

@Component({
  imports: [
    FinanceChanges,
    PaymentHistory,
    RouterLink,
    DatePipe,
    FormsModule,
    LabelPipe,
    MinorPipe,
    Pagination,
    FinanceLines,
  ],
  template: `
    <nav class="switch" aria-label="History sections">
      @for (tab of tabs; track tab.key) {
        <button class="link" [class.chosen]="section() === tab.key" (click)="section.set(tab.key)">
          {{ tab.label }}
        </button>
      }
      <a routerLink="/runs">Earlier runs (V3)</a>
    </nav>
    @if (busy()) {
      <p role="status">Checking reversal…</p>
    }
    @if (saved()) {
      <p class="notice success" role="status">
        Reversal committed. The original allocation remains in history.
        <a routerLink="../exceptions">Review payments and issues</a>
      </p>
    }
    @if (error()) {
      <p class="notice danger" role="alert">{{ error() }}</p>
    }
    @if (section() === 'allocations') {
      <section class="panel" aria-labelledby="allocation-audit">
        <div class="panel-header"><h2 id="allocation-audit">Allocation and reversal history</h2></div>
        @if (allocations(); as data) {
          @if (data.items.length) {
            <div class="inset form-stack">
              @for (item of data.items; track item.id) {
                <details class="finance-candidate">
                  <summary>
                    @if (item.lines[0]; as first) {
                      <strong
                        >{{ first.paymentSourceId }} → {{ first.invoiceSourceId }} ·
                        {{ first.amountMinor | minor: first.currency }}</strong
                      >
                      @if (item.lines.length > 1) {
                        and {{ item.lines.length - 1 }} more
                      }
                      ·
                    }
                    {{ item.type | label }} · {{ item.createdAt | date: 'medium' }} ·
                    {{ item.type === 'AUTOMATIC' ? 'Clerklet' : item.actor }} · {{ item.lines.length }}
                    {{ item.lines.length === 1 ? 'line' : 'lines' }}
                    @if (item.reversedBy) {
                      · Reversed
                    }
                  </summary>
                  <p>
                    {{
                      item.type === 'AUTOMATIC'
                        ? item.reason.replaceAll('source namespace', 'source')
                        : item.reason
                    }}
                  </p>
                  <details>
                    <summary>Technical details</summary>
                    <p class="hint mono wrap">{{ item.actor }}</p>
                    <p class="hint mono wrap">{{ item.id }}</p>
                    @if (item.reversesId) {
                      <p>Reverses {{ item.reversesId }}</p>
                    }
                    @if (item.reversedBy) {
                      <p>Reversed by {{ item.reversedBy }}</p>
                    }
                  </details>
                  <app-finance-lines [workspace]="id" [lines]="item.lines" />
                  @if (!item.reversesId && !item.reversedBy && selected()?.id !== item.id) {
                    <button
                      type="button"
                      class="button compact"
                      [disabled]="busy()"
                      (click)="select(item)"
                    >
                      Reverse allocation
                    </button>
                  }
                  @if (selected()?.id === item.id && impact(); as preview) {
                    <form class="form-stack" (ngSubmit)="reverse(item)">
                      <p>This reverses every line in this group. Other transactions stay in place.</p>
                      <app-finance-changes [value]="preview" />
                      <label class="field"
                        >Reviewed by<input name="actor" maxlength="120" [(ngModel)]="actor" required
                      /></label>
                      <label class="field"
                        >Reversal reason<textarea
                          name="reason"
                          rows="2"
                          maxlength="2000"
                          [(ngModel)]="reason"
                          required
                        ></textarea>
                      </label>
                      <div class="finance-actions">
                        <button
                          type="submit"
                          class="button primary"
                          [disabled]="busy() || !actor.trim() || !reason.trim()"
                        >
                          Confirm reversal
                        </button>
                        <button
                          type="button"
                          class="button"
                          [disabled]="busy()"
                          (click)="selected.set(null)"
                        >
                          Cancel
                        </button>
                      </div>
                    </form>
                  }
                </details>
              }
            </div>
            <app-pagination
              [page]="data.page"
              [size]="data.size"
              [total]="data.total"
              (pageChange)="loadAllocations($event)"
            />
          } @else {
            <p class="inset hint">No allocations have been committed.</p>
          }
        } @else if (!error()) {
          <p class="inset hint" role="status">Loading allocations…</p>
        }
      </section>
    } @else if (section() === 'decisions') {
      <section class="panel" aria-labelledby="review-audit">
        <div class="panel-header"><h2 id="review-audit">Review decisions</h2></div>
        <div class="inset form-stack">
          <app-payment-history />
          <h3>Saved match decisions</h3>
        </div>
        @if (decisions(); as data) {
          @if (data.items.length) {
            <div class="table-scroll">
              <table>
                <thead>
                  <tr>
                    <th scope="col">Decision</th>
                    <th scope="col">Reviewed by</th>
                    <th scope="col">Reason</th>
                    <th scope="col">Resulting state</th>
                    <th scope="col">Recorded</th>
                  </tr>
                </thead>
                <tbody>
                  @for (item of data.items; track item.id) {
                    <tr>
                      <th scope="row">{{ item.action | label }}</th>
                      <td>{{ item.actor }}</td>
                      <td class="wrap">{{ item.reason }}</td>
                      <td>{{ item.resultingState | label }}</td>
                      <td>{{ item.createdAt | date: 'medium' }}</td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
            <app-pagination
              [page]="data.page"
              [size]="data.size"
              [total]="data.total"
              (pageChange)="loadDecisions($event)"
            />
          } @else {
            <p class="inset hint">No saved match decisions have been recorded.</p>
          }
        } @else if (!error()) {
          <p class="inset hint" role="status">Loading decisions…</p>
        }
      </section>
    } @else if (section() === 'imports') {
      <section class="panel">
        <div class="panel-header">
          <div>
            <h2>Import history</h2>
            <p>Downloads contain the original, unchanged files. Check the source before opening them.</p>
          </div>
        </div>
        @if (batches(); as data) {
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Original file</th>
                  <th>Received</th>
                  <th>Source</th>
                  <th>Type</th>
                  <th>New</th>
                  <th>Duplicates</th>
                  <th>Result</th>
                </tr>
              </thead>
              <tbody>
                @for (batch of data.items; track batch.id) {
                  <tr>
                    <th scope="row">
                      <a [href]="api.url(id) + '/imports/' + batch.id + '/source'" download>{{
                        batch.filename
                      }}</a>
                    </th>
                    <td>{{ batch.createdAt | date: 'medium' }}</td>
                    <td>{{ batch.sourceNamespace }}</td>
                    <td>{{ batch.kind | label }}</td>
                    <td>{{ batch.result.accepted }}</td>
                    <td>{{ batch.result.duplicates }}</td>
                    <td>
                      @if (batch.result.valid) {
                        Accepted
                      } @else {
                        <details>
                          <summary>Rejected</summary>
                          @for (issue of batch.result.issues; track $index) {
                            <p>Row {{ issue.record }} · {{ issue.message }}</p>
                          }
                        </details>
                      }
                    </td>
                  </tr>
                } @empty {
                  <tr>
                    <td colspan="7">No imports yet.</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
          <app-pagination
            [page]="data.page"
            [size]="data.size"
            [total]="data.total"
            (pageChange)="history('imports', $event)"
          />
        }
      </section>
    } @else {
      <section class="panel">
        <div class="panel-header">
          <div>
            <h2>Matching history</h2>
            <p>Original results at the time of matching. Open Review for current balances.</p>
          </div>
        </div>
        @if (runs(); as data) {
          @for (run of data.items; track run.id) {
            <div class="inset report">
              <div>
                <strong>{{ run.createdAt | date: 'medium' }}</strong>
                <p>
                  {{ run.autoReferences ? 'Automatic references' : 'Review only' }} ·
                  {{ run.snapshot.automaticGroups }} groups applied · {{ run.windowDays }} days
                </p>
              </div>
              <a routerLink="../exceptions" [queryParams]="{ run: run.id }"
                >{{ run.snapshot.exceptions }} historical cases</a
              >
              <a [href]="api.url(id) + '/runs/' + run.id + '/report'" download
                >Original report (JSONL)</a
              >
            </div>
          } @empty {
            <p class="inset">No matches saved yet.</p>
          }
          <app-pagination
            [page]="data.page"
            [size]="data.size"
            [total]="data.total"
            (pageChange)="history('runs', $event)"
          />
        }
      </section>
    }
  `,
})
export class FinanceAudit {
  readonly tabs = [
    { key: 'allocations', label: 'Allocations' },
    { key: 'imports', label: 'Imports' },
    { key: 'runs', label: 'Matching' },
    { key: 'decisions', label: 'Decisions' },
  ];
  readonly section = signal(
    location.hash === '#decisions'
      ? 'decisions'
      : location.hash === '#imports'
        ? 'imports'
        : location.hash === '#runs'
          ? 'runs'
          : 'allocations',
  );
  readonly impact = signal<BalancePreview | null>(null);
  readonly batches = signal<Page<ImportBatch> | null>(null);
  readonly runs = signal<Page<MatchRun> | null>(null);
  private readonly context = inject(AllocationContext);
  readonly api = inject(FinanceApi);
  private readonly key = new RequestKey();
  readonly id = workspaceId();
  readonly allocations = signal<Page<Settlement> | null>(null);
  readonly decisions = signal<Page<Decision> | null>(null);
  readonly selected = signal<Settlement | null>(null);
  readonly busy = signal(false);
  readonly saved = signal(false);
  readonly error = signal('');
  actor = this.context.operator;
  reason = '';

  constructor() {
    void this.loadAllocations(0);
    void this.loadDecisions(0);
    void this.history('imports', 0);
    void this.history('runs', 0);
  }

  async loadAllocations(page: number) {
    try {
      this.allocations.set(await this.api.allocations(this.id, page));
    } catch (error) {
      this.error.set(messageFor(error));
    }
  }

  async loadDecisions(page: number) {
    try {
      this.decisions.set(await this.api.decisions(this.id, page));
    } catch (error) {
      this.error.set(messageFor(error));
    }
  }

  async history(type: string, page: number) {
    try {
      if (type === 'runs') this.runs.set(await this.api.runs(this.id, page));
      else this.batches.set(await this.api.imports(this.id, page));
    } catch (e) {
      this.error.set(messageFor(e));
    }
  }
  async select(item: Settlement) {
    this.busy.set(true);
    this.impact.set(null);
    if (this.selected()?.id !== item.id) this.reason = '';
    this.selected.set(null);
    try {
      this.impact.set(await this.api.reversalPreview(this.id, item.id));
    } catch (e) {
      this.error.set(messageFor(e));
      return;
    } finally {
      this.busy.set(false);
    }
    this.selected.set(item);
    this.saved.set(false);
    this.error.set('');
  }

  async reverse(item: Settlement) {
    const actor = this.actor.trim();
    const reason = this.reason.trim();
    const preview = this.impact();
    if (!actor || !reason || this.busy() || !preview || this.selected()?.id !== item.id) return;
    this.busy.set(true);
    this.error.set('');
    try {
      await this.api.reverse(
        this.id,
        item.id,
        this.key.for([item.id, actor, reason, preview.revision]),
        actor,
        reason,
        preview.revision,
      );
      this.key.clear();
      this.context.operator = actor;
      this.selected.set(null);
      this.saved.set(true);
      await this.loadAllocations(0);
    } catch (error) {
      if (balanceConflict(error)) {
        await this.select(item);
        if (this.impact())
          this.error.set('Balances changed. Check this updated preview before confirming again.');
        return;
      }
      this.error.set(messageFor(error));
    } finally {
      this.busy.set(false);
    }
  }
}
