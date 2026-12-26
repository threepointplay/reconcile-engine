import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';

import { messageFor, Page } from '../shared/api';
import { LabelPipe, MinorPipe, Pagination, Status } from '../shared/presentation';
import {
  AdvisoryRank,
  BalancePreview,
  ExceptionCase,
  FinanceApi,
  MatchRun,
  Proposal,
  RequestKey,
  ReviewAction,
  ReviewCommand,
  workspaceId,
} from './finance-api';
import { FinanceChanges, FinanceLines } from './finance-tables';

@Component({
  imports: [
    DatePipe,
    FormsModule,
    RouterLink,
    LabelPipe,
    MinorPipe,
    Pagination,
    Status,
    FinanceChanges,
    FinanceLines,
  ],
  template: `
    <section class="panel" aria-labelledby="queue-heading">
      <div class="panel-header"><h2 id="queue-heading">Exception queue</h2></div>
      @if (runs(); as history) {
        @if (history.items.length) {
          <form class="inset finance-filters" (ngSubmit)="load(0)">
            <label class="field"
              >Reconciliation run
              <select name="run" [ngModel]="run" (ngModelChange)="selectRun($event)">
                @for (entry of history.items; track entry.id) {
                  <option [value]="entry.id">
                    {{ entry.createdAt | date: 'medium' }} · {{ entry.snapshot.exceptions }} cases
                  </option>
                }
              </select>
            </label>
            <label class="field"
              >Search exception or source ID<input
                type="search"
                name="search"
                maxlength="256"
                [(ngModel)]="search"
            /></label>
            <label class="field"
              >Review status<select name="state" [(ngModel)]="state">
                <option value="">All cases</option>
                <option value="OPEN">Open</option>
                <option value="CONFIRMED">Confirmed</option>
                <option value="REJECTED">Rejected</option>
                <option value="DISMISSED">Dismissed</option>
              </select></label
            >
            <button type="submit" class="button">Apply filters</button>
          </form>
          @if (cases(); as queue) {
            @if (queue.items.length) {
              <div class="table-scroll">
                <table>
                  <thead>
                    <tr>
                      <th scope="col">Case</th>
                      <th scope="col">Source records</th>
                      <th scope="col">Proposals</th>
                      <th scope="col">Review</th>
                    </tr>
                  </thead>
                  <tbody>
                    @for (item of queue.items; track item.id) {
                      <tr>
                        <th scope="row">
                          <button
                            type="button"
                            class="button quiet compact"
                            [attr.aria-pressed]="active()?.id === item.id"
                            [disabled]="busy()"
                            (click)="open(item)"
                          >
                            {{ item.category | label }}
                          </button>
                        </th>
                        <td>{{ recordSummary(item) }}</td>
                        <td>{{ item.proposals.length }}</td>
                        <td><app-status [value]="item.reviewState" /></td>
                      </tr>
                    }
                  </tbody>
                </table>
              </div>
              <app-pagination
                [page]="queue.page"
                [size]="queue.size"
                [total]="queue.total"
                (pageChange)="load($event)"
              />
            } @else {
              <p class="inset hint">No exceptions match these filters.</p>
            }
          } @else if (!error()) {
            <p class="inset hint" role="status">Loading exceptions…</p>
          }
        } @else {
          <p class="inset hint">Run reconciliation from the overview to build the queue.</p>
        }
      } @else if (!error()) {
        <p class="inset hint" role="status">Loading reconciliation history…</p>
      }
    </section>

    @if (active(); as item) {
      <section class="panel" aria-labelledby="case-heading">
        <div class="panel-header">
          <h2 id="case-heading">{{ item.category | label }} details</h2>
          <app-status [value]="item.reviewState" />
        </div>
        <div class="inset form-stack">
          <p>{{ item.message }}</p>
          @if (item.related.length) {
            <details open>
              <summary>Source records at the time of the run</summary>
              <div class="table-scroll">
                <table>
                  <thead>
                    <tr>
                      <th scope="col">Record</th>
                      <th scope="col">Type</th>
                      <th scope="col">Customer</th>
                      <th scope="col">Date</th>
                      <th scope="col">Remaining at run</th>
                    </tr>
                  </thead>
                  <tbody>
                    @for (record of item.related; track record.id) {
                      <tr>
                        <th scope="row">
                          <a
                            [routerLink]="['../', record.kind === 'invoice' ? 'invoices' : 'payments']"
                            [queryParams]="{ record: record.id }"
                            >{{ record.sourceId }}</a
                          >
                        </th>
                        <td>{{ record.kind | label }}</td>
                        <td>{{ record.customer || '—' }}</td>
                        <td>{{ record.date }}</td>
                        <td>{{ record.remainingMinor | minor: record.currency }}</td>
                      </tr>
                    }
                  </tbody>
                </table>
              </div>
            </details>
          }
          @if (item.reviewState === 'OPEN') {
            <div class="field-grid">
              <label class="field"
                >Operator ID<input maxlength="120" [(ngModel)]="actor" required
              /></label>
              <label class="field"
                >Review reason<textarea
                  rows="2"
                  maxlength="2000"
                  [(ngModel)]="reason"
                  required
                ></textarea>
              </label>
            </div>
          }
          @if (item.reviewState === 'OPEN' && item.proposals.length) {
            <div class="finance-actions">
              <button
                class="button"
                type="button"
                [disabled]="advising() || busy()"
                (click)="requestAdvice()"
              >
                {{ advising() ? 'Requesting advisory…' : 'Request advisory ranking' }}
              </button>
            </div>
            @if (advice(); as result) {
              <div class="notice" role="status">
                @if (result.mode === 'mock') {
                  <strong>Simulated advisory</strong>
                } @else if (result.mode === 'live') {
                  <strong>Model advisory</strong>
                }
                @switch (result.status) {
                  @case ('recommended') {
                    <p>Suggested order {{ rankLabels(item, result) }}. Verify against the remittance.</p>
                  }
                  @case ('abstained') {
                    <p>No proposal recommended. {{ result.reason | label }}</p>
                  }
                  @case ('disabled') {
                    <p>Advisory ranking is disabled.</p>
                  }
                  @case ('unavailable') {
                    <p>
                      Advisory ranking is unavailable. The evidence and review controls are available.
                    </p>
                  }
                }
              </div>
            }
          }
          @for (candidate of item.proposals; track candidate.id; let index = $index) {
            <section class="finance-candidate" [attr.aria-label]="'Proposal ' + (index + 1)">
              <h3>Proposal {{ index + 1 }}</h3>
              <p>
                {{ candidate.evidence }}
                @if (candidate.decision) {
                  · {{ candidate.decision | label }} decision recorded
                }
              </p>
              <app-finance-lines [workspace]="id" [lines]="candidate.lines" [records]="item.related" />
              @if (item.reviewState === 'OPEN' && !candidate.decision) {
                <div class="finance-actions">
                  <button
                    class="button compact"
                    type="button"
                    [disabled]="busy()"
                    (click)="preview(candidate)"
                  >
                    Preview proposal {{ index + 1 }}
                  </button>
                  <button
                    class="button compact"
                    type="button"
                    [disabled]="!canReview()"
                    (click)="review('REJECT', candidate)"
                  >
                    Reject proposal {{ index + 1 }}
                  </button>
                </div>
                @if (balancePreview(); as current) {
                  @if (current.proposalId === candidate.id) {
                    <app-finance-changes [value]="current.value" />
                    <button
                      class="button primary"
                      type="button"
                      [disabled]="!canReview()"
                      (click)="review('CONFIRM', candidate)"
                    >
                      Confirm proposal {{ index + 1 }}
                    </button>
                  }
                }
              }
            </section>
          }
          @if (item.reviewState === 'OPEN') {
            <div class="finance-actions">
              <button
                class="button"
                type="button"
                [disabled]="!canReview()"
                (click)="review('DISMISS', null)"
              >
                Dismiss case
              </button>
              <a class="button" routerLink="../allocate">Enter manual allocation</a>
            </div>
          }
        </div>
      </section>
    }
    @if (busy()) {
      <p class="notice" role="status">Processing review…</p>
    }
    @if (saved()) {
      <p class="notice success" role="status">{{ saved() }}</p>
    }
    @if (error()) {
      <p class="notice danger" role="alert">{{ error() }}</p>
    }
  `,
})
export class FinanceExceptions {
  private readonly api = inject(FinanceApi);
  private readonly route = inject(ActivatedRoute);
  private readonly key = new RequestKey();
  readonly id = workspaceId();
  readonly runs = signal<Page<MatchRun> | null>(null);
  readonly cases = signal<Page<ExceptionCase> | null>(null);
  readonly active = signal<ExceptionCase | null>(null);
  readonly balancePreview = signal<{ proposalId: string; value: BalancePreview } | null>(null);
  readonly advice = signal<AdvisoryRank | null>(null);
  readonly advising = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly saved = signal('');
  run = '';
  state = '';
  search = '';
  actor = '';
  reason = '';
  private query = 0;

  constructor() {
    void this.initialize();
  }

  private async initialize() {
    try {
      const history = await this.api.runs(this.id);
      const selected = this.route.snapshot.queryParamMap.get('run');
      if (selected && !history.items.some((entry) => entry.id === selected)) {
        const historical = await this.api.getRun(this.id, selected);
        history.items.push(historical);
      }
      this.runs.set(history);
      this.run = selected ?? history.items[0]?.id ?? '';
      if (this.run) await this.load(0);
    } catch (error) {
      this.error.set(messageFor(error));
    }
  }

  selectRun(run: string) {
    this.run = run;
    this.active.set(null);
    this.saved.set('');
    void this.load(0);
  }

  async load(page: number) {
    const request = ++this.query;
    const selected = this.active()?.id;
    this.cases.set(null);
    this.error.set('');
    try {
      const data = await this.api.exceptions(this.id, this.run, this.state, this.search, page);
      if (request !== this.query) return;
      this.cases.set(data);
      this.active.set(data.items.find((entry) => entry.id === selected) ?? null);
    } catch (error) {
      if (request === this.query) this.error.set(messageFor(error));
    }
  }

  open(item: ExceptionCase) {
    this.active.set(item);
    this.balancePreview.set(null);
    this.advice.set(null);
    this.reason = '';
    this.error.set('');
    this.saved.set('');
  }

  rankLabels(item: ExceptionCase, advice: AdvisoryRank) {
    return advice.ranked
      .map((id) => `proposal ${item.proposals.findIndex((candidate) => candidate.id === id) + 1}`)
      .join(', ');
  }

  async requestAdvice() {
    const item = this.active();
    if (!item) return;
    this.advising.set(true);
    this.advice.set(null);
    this.error.set('');
    try {
      const result = await this.api.advice(this.id, item.id);
      if (this.active()?.id === item.id) this.advice.set(result);
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.advising.set(false);
    }
  }

  canReview() {
    return !this.busy() && this.actor.trim() !== '' && this.reason.trim() !== '';
  }

  recordSummary(item: ExceptionCase) {
    const labels = item.related
      .slice(0, 4)
      .map((record) => record.sourceId)
      .join(', ');
    return labels + (item.related.length > 4 ? ', …' : '') || '—';
  }

  async preview(candidate: Proposal) {
    const active = this.active()?.id;
    this.balancePreview.set(null);
    this.busy.set(true);
    this.error.set('');
    try {
      const value = await this.api.preview(this.id, candidate.lines);
      if (this.active()?.id === active) this.balancePreview.set({ proposalId: candidate.id, value });
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.busy.set(false);
    }
  }

  async review(action: ReviewAction, candidate: Proposal | null) {
    const item = this.active();
    if (!item || !this.canReview()) return;
    const preview = this.balancePreview();
    if (action === 'CONFIRM' && (!preview || preview.proposalId !== candidate?.id)) return;
    const command: ReviewCommand = {
      action,
      proposalId: candidate?.id ?? null,
      expectedRevision: action === 'CONFIRM' ? (preview?.value.revision ?? null) : null,
      actor: this.actor.trim(),
      reason: this.reason.trim(),
    };
    this.busy.set(true);
    this.error.set('');
    this.saved.set('');
    try {
      await this.api.review(this.id, item.id, this.key.for([item.id, command]), command);
      this.key.clear();
      this.balancePreview.set(null);
      this.advice.set(null);
      this.reason = '';
      await this.load(this.cases()?.page ?? 0);
      this.saved.set(
        action === 'CONFIRM'
          ? 'Proposal confirmed and allocation committed.'
          : 'Review decision recorded.',
      );
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.busy.set(false);
    }
  }
}
