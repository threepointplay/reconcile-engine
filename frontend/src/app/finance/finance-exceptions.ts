import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';

import { messageFor, Page } from '../shared/api';
import { LabelPipe, MinorPipe, Pagination, Status } from '../shared/presentation';
import {
  AdvisoryRank,
  AllocationContext,
  balanceConflict,
  BalancePreview,
  CurrentWork,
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
      <div class="panel-header">
        <h2 id="queue-heading">{{ run ? 'Historical cases' : 'Current work' }}</h2>
        @if (!run) {
          <a class="button" [href]="api.url(id) + '/current-work?download=true'" download
            >Export current work</a
          >
        }
      </div>
      @if (receipt; as result) {
        <div class="inset">
          <p class="notice success" role="status">
            Allocation committed. Balances below are from the time of posting.
          </p>
          <app-finance-lines [workspace]="id" [lines]="result.settlement.lines" />
          <app-finance-changes [value]="result.balances" [committed]="true" />
        </div>
      }
      @if (!run && current(); as snapshot) {
        <div class="inset">
          <p>
            {{ snapshot.counts.actionable }} actionable · {{ snapshot.counts.blocked }} blocked ·
            {{ snapshot.counts.unassessed }} unassessed · Updated {{ snapshot.asOf | date: 'medium' }}
          </p>
          @switch (snapshot.runCoverage) {
            @case ('NO_RUN') {
              <p>
                No reconciliation run yet. Current suggestions use a {{ snapshot.windowDays }} day
                window.
              </p>
            }
            @case ('STALE') {
              <p>Balances changed since the last run. Suggestions use current balances.</p>
            }
            @case ('LIMITED') {
              <p>The last run could not assess every record.</p>
            }
          }
          @if (snapshot.assessment === 'LIMITED') {
            <p>Search was limited. Check unassessed records manually.</p>
          }
          @for (entry of snapshot.progress; track entry.control.currency) {
            <p>
              <a routerLink="../payments" [queryParams]="{ status: 'AVAILABLE' }"
                >{{ entry.control.unapplied | minor: entry.control.currency }} unapplied</a
              >
              ·
              <a routerLink="../invoices" [queryParams]="{ status: 'AVAILABLE' }"
                >{{ entry.control.outstanding | minor: entry.control.currency }} outstanding</a
              >
              @if (!entry.control.valid) {
                <strong>Balance check failed</strong>
              }
            </p>
          }
        </div>
      }
      @if (runs(); as history) {
        <form class="inset finance-filters" (ngSubmit)="load(0)">
          <label class="field"
            >View
            <select [disabled]="busy()" name="run" [ngModel]="run" (ngModelChange)="selectRun($event)">
              <option value="">Current work</option>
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
          @if (run) {
            <label class="field"
              >Review status<select name="state" [(ngModel)]="state">
                <option value="">All cases</option>
                <option value="OPEN">Open</option>
                <option value="CONFIRMED">Confirmed</option>
                <option value="REJECTED">Rejected</option>
                <option value="DISMISSED">Dismissed</option>
              </select></label
            >
          }
          <button type="submit" class="button" [disabled]="busy()">
            {{ run ? 'Apply filters' : 'Refresh results' }}
          </button>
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
                    <th scope="col">{{ run ? 'Recorded review' : 'Status' }}</th>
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
                      <td><app-status [value]="item.status ?? item.reviewState" /></td>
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
            @if (!run && !search.trim()) {
              <p class="inset hint">
                No current payment or evidence issues. Check <a routerLink="../invoices">invoices</a> for
                outstanding balances or <a routerLink="../imports">import records</a>.
              </p>
            } @else {
              <p class="inset hint">No exceptions match these filters.</p>
            }
          }
        } @else if (!error()) {
          <p class="inset hint" role="status">Loading exceptions…</p>
        }
      } @else if (!error()) {
        <p class="inset hint" role="status">Loading reconciliation history…</p>
      }
    </section>

    @if (active(); as item) {
      <section class="panel" aria-labelledby="case-heading">
        <div class="panel-header">
          <h2 id="case-heading">{{ item.category | label }} details</h2>
          <app-status [value]="item.status ?? item.reviewState" />
        </div>
        <div class="inset form-stack">
          <p>{{ item.message }}</p>
          @if (item.related.length) {
            <details open>
              <summary>
                {{ run ? 'Source records at the time of the run' : 'Current source balances' }}
              </summary>
              <div class="table-scroll">
                <table>
                  <thead>
                    <tr>
                      <th scope="col">Record</th>
                      <th scope="col">Type</th>
                      <th scope="col">Customer</th>
                      <th scope="col">Date</th>
                      <th scope="col">{{ run ? 'Remaining at run' : 'Remaining now' }}</th>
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
          @if (!run && (item.reviewState === 'OPEN' || reason)) {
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
          @if (!run && item.reviewState === 'OPEN' && item.proposals.length) {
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
          @if (!run && item.reviewState === 'CURRENT' && item.proposals.length) {
            <p>
              These are current suggestions. Check the remittance and use manual allocation to apply one.
            </p>
          }
          @for (candidate of item.proposals; track candidate.id ?? $index; let index = $index) {
            <section class="finance-candidate" [attr.aria-label]="'Proposal ' + (index + 1)">
              <h3>Proposal {{ index + 1 }}</h3>
              <p>
                {{ candidate.evidence }}
                @if (candidate.decision) {
                  · {{ candidate.decision | label }} decision recorded
                }
              </p>
              <app-finance-lines [workspace]="id" [lines]="candidate.lines" [records]="item.related" />
              @if (!run && item.reviewState === 'OPEN' && !candidate.decision) {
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
          @if (!run && item.reviewState === 'OPEN') {
            <div class="finance-actions">
              <button
                class="button"
                type="button"
                [disabled]="!canReview()"
                (click)="review('DISMISS', null)"
              >
                Dismiss case
              </button>
              <span class="hint"
                >Dismissal closes only this run’s case. Any remaining balance or source issue stays
                visible.</span
              >
            </div>
          }
          @if (!run && canAllocate(item)) {
            <a
              class="button"
              routerLink="../allocate"
              [queryParams]="{ case: item.id }"
              (click)="remember(item)"
              >Enter manual allocation</a
            >
          }
          @if (!run && item.category.startsWith('IMPORT_')) {
            <a routerLink="../imports">Check imports</a>
            <a [href]="api.url(id) + '/imports/' + item.id + '/source'" download
              >Download rejected file</a
            >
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
  readonly id = workspaceId();
  readonly api = inject(FinanceApi);
  readonly current = signal<CurrentWork | null>(null);
  private readonly context = inject(AllocationContext);
  readonly receipt = this.context.receipt?.workspace === this.id ? this.context.receipt : undefined;
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly key = new RequestKey();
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
    this.context.receipt = undefined;
    this.route.queryParamMap.pipe(takeUntilDestroyed()).subscribe((params) => {
      const selected = params.get('view') === 'current' ? null : params.get('run');
      void this.initialize(selected);
    });
  }

  private async initialize(selected: string | null) {
    const request = ++this.query;
    this.run = selected ?? '';
    this.active.set(null);
    this.cases.set(null);
    this.runs.set(null);
    this.balancePreview.set(null);
    this.current.set(null);
    this.saved.set('');
    this.error.set('');
    this.search = '';
    this.state = '';
    try {
      const history = await this.api.runs(this.id);
      if (selected && !history.items.some((entry) => entry.id === selected)) {
        const historical = await this.api.getRun(this.id, selected);
        history.items.push(historical);
      }
      if (request !== this.query) return;
      this.runs.set(history);
      await this.load(0);
    } catch (error) {
      if (request === this.query) this.error.set(messageFor(error));
    }
  }

  selectRun(run: string) {
    void this.router.navigate([], { relativeTo: this.route, queryParams: run ? { run } : {} });
  }

  async load(page: number) {
    const request = ++this.query;
    const selected = this.active()?.id;
    this.active.set(null);
    this.balancePreview.set(null);
    this.advice.set(null);
    this.current.set(null);
    this.cases.set(null);
    this.error.set('');
    try {
      let data: Page<ExceptionCase>;
      if (this.run) {
        data = await this.api.exceptions(this.id, this.run, this.state, this.search, page);
      } else {
        const snapshot = await this.api.current(this.id);
        if (request !== this.query) return;
        this.current.set(snapshot);
        const query = this.search.trim().toLowerCase();
        const matches = snapshot.conditions.filter((item) =>
          [
            item.category,
            item.category.replaceAll('_', ' '),
            item.message,
            ...item.related.map((r) => r.sourceId),
          ].some((text) => text.toLowerCase().includes(query)),
        );
        const size = 20;
        page = Math.min(page, Math.max(0, Math.ceil(matches.length / size) - 1));
        data = {
          items: matches.slice(page * size, (page + 1) * size),
          page,
          size,
          total: matches.length,
        };
      }
      if (request !== this.query) return;
      this.cases.set(data);
      this.active.set(data.items.find((entry) => entry.id === selected) ?? null);
    } catch (error) {
      if (request === this.query) this.error.set(messageFor(error));
    }
  }

  canAllocate(item: ExceptionCase) {
    return item.related.some((record) => record.kind === 'payment' && record.remainingMinor !== '0');
  }

  remember(item: ExceptionCase) {
    this.context.draft = { workspace: this.id, caseId: item.id, actor: this.actor, reason: this.reason };
  }

  private async recover(error: unknown) {
    if (!balanceConflict(error)) {
      this.error.set(messageFor(error));
      return;
    }
    this.balancePreview.set(null);
    await this.load(this.cases()?.page ?? 0);
    if (!this.error())
      this.error.set(
        'The balances or review changed. Check the updated records and preview again before confirming.',
      );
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
    if (!item?.sourceExceptionId) return;
    this.advising.set(true);
    this.advice.set(null);
    this.error.set('');
    try {
      const result = await this.api.advice(this.id, item.sourceExceptionId);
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
    if (!candidate.id || this.busy() || this.run) return;
    const active = this.active()?.id;
    this.balancePreview.set(null);
    this.busy.set(true);
    this.error.set('');
    try {
      const value = await this.api.preview(this.id, candidate.lines);
      if (value.revision !== this.current()?.revision) {
        await this.load(this.cases()?.page ?? 0);
        if (!this.error())
          this.error.set('Balances changed. Check the updated records and preview again.');
        return;
      }
      if (this.active()?.id === active) this.balancePreview.set({ proposalId: candidate.id, value });
    } catch (error) {
      await this.recover(error);
    } finally {
      this.busy.set(false);
    }
  }

  async review(action: ReviewAction, candidate: Proposal | null) {
    const item = this.active();
    if (!item?.sourceExceptionId || item.reviewState !== 'OPEN' || this.run || !this.canReview()) return;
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
      await this.api.review(
        this.id,
        item.sourceExceptionId,
        this.key.for([item.sourceExceptionId, command]),
        command,
      );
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
      await this.recover(error);
    } finally {
      this.busy.set(false);
    }
  }
}
