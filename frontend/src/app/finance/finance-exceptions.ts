import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';

import { messageFor, Page } from '../shared/api';
import { Progress, nextTask } from './persistent-workspace';
import { LabelPipe, MinorPipe, Pagination } from '../shared/presentation';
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
    Progress,
    FinanceChanges,
    FinanceLines,
  ],
  template: `<div class="section-heading">
      <h2 id="queue-heading">{{ run ? 'Historical cases' : 'Current work' }}</h2>
      @if (!run) {
        <a routerLink="../allocate">Manual allocation</a>
      } @else {
        <a routerLink=".">Return to current work</a>
      }
    </div>
    @if (run) {
      <p class="notice">
        This is the original matching evidence with recorded decisions. Amounts may have changed since
        then.
      </p>
    }
    @if (matched(); as result) {
      <p role="status" class="notice success">
        @if (!result.autoReferences) {
          Review only. No payments applied.
        } @else if (!result.snapshot.automaticAllocations) {
          @if (current()?.counts?.actionable) {
            Ready for review. No payments were applied automatically.
          } @else {
            Matching saved. No payments were applied automatically.
          }
        } @else {
          <span
            >Applied automatically on {{ result.createdAt | date: 'short' }} ·
            @if (current(); as state) {
              @if (state.latestRunId === result.id) {
                @for (amount of state.latestAutomaticAmounts; track amount.currency) {
                  <strong>{{ amount.amountMinor | minor: amount.currency }} </strong>
                }
              } @else {
                {{ result.snapshot.automaticAllocations }} allocation lines
              }
            }
          </span>
        }
        {{ result.snapshot.recordLimitReached ? 'Some records could not be assessed.' : '' }}
        <a routerLink="../audit" fragment="runs">See matching history</a>
      </p>
    }
    @if (error()) {
      <p class="notice danger" role="alert" tabindex="-1" id="review-error">{{ error() }}</p>
    }
    @if (saved()) {
      <p class="notice success" role="status">{{ saved() }}</p>
    }
    @if (receipt; as result) {
      <section class="panel inset receipt" tabindex="-1" id="receipt">
        <div class="section-heading">
          <h2 role="status">Allocation saved</h2>
          <a routerLink="../audit">View history</a>
        </div>
        @for (line of result.settlement.lines; track $index) {
          <p>
            <strong>{{ line.amountMinor | minor: line.currency }}</strong> applied from
            {{ line.paymentSourceId }} to {{ line.invoiceSourceId }}
          </p>
        }
        <p class="hint">Remaining balances at the time of posting</p>
        <app-finance-changes [value]="result.balances" [committed]="true" />
        @if (cases()?.items?.length) {
          <button class="button primary" (click)="next()">Review next</button>
        }
      </section>
    }
    @if (current(); as snapshot) {
      <app-progress [state]="snapshot" [compact]="true" />
    }
    @if (busy()) {
      <p role="status">Checking your review…</p>
    }
    @if (runs(); as history) {
      <details
        class="filter-panel"
        [open]="!!run || !!state || !!search || (!!cases() && cases()!.total > 1)"
      >
        <summary>Search, filters and past matches</summary>
        <form class="finance-filters review-tools" (ngSubmit)="load(0)">
          <label class="field"
            >Search<input
              type="search"
              placeholder="Customer, number or issue"
              name="search"
              [(ngModel)]="search"
              maxlength="256"
          /></label>
          <label class="field"
            >Filter<select name="state" [(ngModel)]="state">
              <option value="">All items</option>
              @if (!run) {
                <option value="ACTIONABLE">Ready to review</option>
                <option value="BLOCKED">Blocked</option>
                <option value="UNASSESSED">Unassessed</option>
              } @else {
                <option value="OPEN">Open</option>
                <option value="CONFIRMED">Confirmed</option>
                <option value="REJECTED">Rejected</option>
                <option value="DISMISSED">Dismissed</option>
              }
            </select></label
          >
          @if (history.items.length) {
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
          }
          <button class="button" [disabled]="busy()">Apply filters</button>
        </form>
      </details>
      @if (cases(); as queue) {
        @if (queue.items.length) {
          <div class="review-grid">
            <section class="panel review-list" aria-label="Review items" id="review-list">
              <table>
                <tbody>
                  @for (item of queue.items; track item.id) {
                    <tr [class.chosen]="active()?.id === item.id">
                      <th scope="row">
                        <button
                          type="button"
                          class="pick"
                          [attr.aria-description]="recordSummary(item)"
                          [attr.aria-pressed]="active()?.id === item.id"
                          [attr.aria-label]="item.category | label"
                          [disabled]="busy()"
                          (click)="open(item)"
                        >
                          @if (item.related[0]; as first) {
                            <strong
                              >{{ first.customer || first.sourceId }} ·
                              {{ first.remainingMinor | minor: first.currency }}</strong
                            >
                            <small>{{ first.date }} · {{ recordSummary(item) }}</small>
                          }
                          <span>{{ item.category | label }}</span>
                          @if (item.status && item.status !== 'ACTIONABLE') {
                            <small>{{ item.status | label }}</small>
                          }
                        </button>
                      </th>
                      @if (run) {
                        <td>{{ item.reviewState | label }}</td>
                      }
                    </tr>
                  }
                </tbody>
              </table>
              <app-pagination
                [page]="queue.page"
                [size]="queue.size"
                [total]="queue.total"
                (pageChange)="load($event)"
              />
            </section>
            @if (active(); as item) {
              <section class="panel form-stack inset review-detail" aria-labelledby="case-heading">
                <div>
                  <h2 tabindex="-1" id="case-heading">{{ item.category | label }} details</h2>
                  <p class="hint">{{ friendly(item.message) }}</p>
                </div>
                @if (!run && canAllocate(item)) {
                  <a
                    class="link"
                    routerLink="../allocate"
                    [queryParams]="{ case: item.id }"
                    (click)="remember(item)"
                    >Enter manual allocation</a
                  >
                }
                @if (item.proposals.length > 1) {
                  <p>
                    Compare each payment and invoice below. Choose only the lines your records support.
                  </p>
                }
                @for (candidate of item.proposals; track candidate.id ?? $index; let index = $index) {
                  <section class="finance-candidate" [attr.aria-label]="'Proposal ' + (index + 1)">
                    <h3>{{ question(item, candidate, index) }}</h3>
                    <p>
                      {{ friendly(candidate.evidence) }}
                      @if (candidate.decision) {
                        · {{ candidate.decision | label }} decision recorded
                      }
                    </p>
                    <app-finance-lines
                      [workspace]="id"
                      [lines]="candidate.lines"
                      [records]="item.related"
                    />
                    @if (!run && item.reviewState === 'OPEN' && candidate.id && !candidate.decision) {
                      <div class="finance-actions">
                        <button
                          class="button compact"
                          [class.primary]="item.proposals.length === 1 && !balancePreview()"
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
                    }
                  </section>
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

                @if (balancePreview(); as preview) {
                  <h3 id="proposal-preview" tabindex="-1">Check remaining balances</h3>
                  <app-finance-changes [value]="preview.value" />
                  @for (candidate of item.proposals; track $index) {
                    @if (candidate.id === preview.proposalId) {
                      <button
                        class="button primary"
                        [disabled]="!canReview()"
                        (click)="review('CONFIRM', candidate)"
                      >
                        Confirm proposal {{ $index + 1 }}
                      </button>
                    }
                  }
                }
                @if (item.related.length) {
                  <details [open]="item.proposals.length === 0">
                    <summary>
                      {{ run ? 'Source records at the time of the run' : 'Current source balances' }}
                    </summary>
                    <div class="table-scroll evidence">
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
                                  [routerLink]="[
                                    '../',
                                    record.kind === 'invoice' ? 'invoices' : 'payments',
                                  ]"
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

                @if (!run && item.reviewState === 'CURRENT' && item.proposals.length) {
                  <p class="hint">
                    These suggestions use today’s balances. Check your records and enter a manual
                    allocation to apply one.
                  </p>
                }
                @if (!run && item.reviewState === 'OPEN') {
                  <details>
                    <summary>Other review options</summary>
                    <p class="hint">
                      Dismissal closes only this saved case. Remaining money and source issues stay
                      visible.
                    </p>
                    <button
                      class="button compact"
                      [disabled]="!canReview()"
                      (click)="review('DISMISS', null)"
                    >
                      Dismiss case
                    </button>
                    <p class="hint">
                      Optional advice can rank suggestions. In live mode this sends matching details to
                      your configured provider. It cannot apply payments.
                    </p>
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
                              <p>
                                Suggested order {{ rankLabels(item, result) }}. Verify against the
                                remittance.
                              </p>
                            }
                            @case ('abstained') {
                              <p>No proposal recommended. {{ result.reason | label }}</p>
                            }
                            @case ('disabled') {
                              <p>Advisory ranking is disabled.</p>
                            }
                            @case ('unavailable') {
                              <p>
                                Advisory ranking is unavailable. The evidence and review controls are
                                available.
                              </p>
                            }
                          }
                        </div>
                      }
                    }
                  </details>
                }
                @if (!run && item.category.startsWith('IMPORT_')) {
                  <a routerLink="../audit" fragment="imports">Check import history</a>
                  <a [href]="api.url(id) + '/imports/' + item.id + '/source'" download
                    >Download rejected file</a
                  >
                  <p class="hint">
                    Original file, unchanged. Check the source before opening. This evidence stays in
                    Review after a correction.
                  </p>
                }
              </section>
            }
          </div>
        } @else if (!run && !search.trim() && !state && current(); as empty) {
          <section class="prompt">
            @if (task(empty) === 'clear') {
              <div class="step">
                <span class="seal" aria-hidden="true">✓</span>
                <div>
                  <h2>All tidy!</h2>
                  <p>No current payment or evidence issues. All invoices are settled.</p>
                </div>
              </div>
              <a class="button primary" routerLink="../export">Export results</a>
            } @else if (task(empty) === 'owed') {
              <p>No current payment or evidence issues. Some invoices are still outstanding.</p>
              <a routerLink="../invoices" [queryParams]="{ status: 'AVAILABLE' }"
                >View outstanding invoices</a
              >
            } @else {
              <p>Check your balances or bring in the next file.</p>
              <a routerLink="../imports">Import records</a>
            }
          </section>
        } @else {
          <p class="hint">No items match this view.</p>
        }
      } @else if (!error()) {
        <p role="status">Checking current balances…</p>
      }
    } @else if (!error()) {
      <p role="status">Opening review…</p>
    } `,
})
export class FinanceExceptions {
  readonly id = workspaceId();
  readonly api = inject(FinanceApi);
  readonly current = signal<CurrentWork | null>(null);
  private readonly context = inject(AllocationContext);
  readonly task = nextTask;
  readonly matched = signal<MatchRun | null>(null);
  receipt = this.context.receipt?.workspace === this.id ? this.context.receipt : undefined;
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
  actor = this.context.operator;
  reason = '';
  private query = 0;
  private prior = this.context.queue?.workspace === this.id ? this.context.queue : undefined;
  friendly(text: string) {
    return text
      .replaceAll('source namespace', 'source')
      .replaceAll('association with remittance evidence', 'match against your records');
  }
  question(item: ExceptionCase, candidate: Proposal, index: number) {
    if (item.proposals.length !== 1 || candidate.lines.length !== 1) return 'Proposal ' + (index + 1);
    const line = candidate.lines[0];
    const payment = item.related.find((r) => r.id === line.paymentId);
    const invoice = item.related.find((r) => r.id === line.invoiceId);
    if (!payment || !invoice) return 'Proposed allocation';
    return (
      'Apply ' +
      new MinorPipe().transform(line.amountMinor, payment.currency) +
      ' from ' +
      (payment.customer || payment.sourceId) +
      ' to invoice ' +
      invoice.sourceId +
      '?'
    );
  }
  focus(id: string) {
    requestAnimationFrame(() => document.getElementById(id)?.focus());
  }
  next() {
    const item = this.active() ?? this.cases()?.items[0];
    if (item) this.open(item);
  }

  constructor() {
    this.context.receipt = undefined;
    this.context.queue = undefined;
    this.route.queryParamMap.pipe(takeUntilDestroyed()).subscribe((params) => {
      const selected = params.get('view') === 'current' ? null : params.get('run');
      void this.initialize(selected, params.get('view') === 'current' ? params.get('run') : null);
    });
  }

  private async initialize(selected: string | null, result: string | null) {
    const request = ++this.query;
    this.run = selected ?? '';
    this.matched.set(null);
    if (selected) this.receipt = undefined;
    this.reason = '';
    this.active.set(null);
    this.cases.set(null);
    this.runs.set(null);
    this.balancePreview.set(null);
    this.current.set(null);
    this.saved.set('');
    this.error.set('');
    this.search = this.prior?.search ?? '';
    this.state = this.prior?.state ?? '';
    try {
      const history = await this.api.runs(this.id);
      if (selected && !history.items.some((entry) => entry.id === selected)) {
        const historical = await this.api.getRun(this.id, selected);
        history.items.push(historical);
      }
      if (request !== this.query) return;
      this.runs.set(history);
      if (result) this.matched.set(history.items.find((r) => r.id === result) ?? null);
      await this.load(this.prior?.page ?? 0);
    } catch (error) {
      if (request !== this.query) return;
      if (selected) {
        this.error.set(messageFor(error));
        return;
      }
      this.runs.set({ page: 0, items: [], size: 25, total: 0 });
      await this.load(this.prior?.page ?? 0);
      if (!this.error())
        this.error.set('Matching history is unavailable. Showing current balances only.');
    }
  }

  selectRun(run: string) {
    void this.router.navigate([], { relativeTo: this.route, queryParams: run ? { run } : {} });
  }

  async load(page: number) {
    const request = ++this.query;
    const selected = this.active()?.id ?? this.prior?.selected;
    const scroll = this.prior?.scroll ?? document.getElementById('review-list')?.scrollTop ?? 0;
    this.prior = undefined;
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
        const matches = snapshot.conditions
          .filter((item) => !this.state || item.status === this.state)
          .filter((item) =>
            [
              item.category,
              item.category.replaceAll('_', ' '),
              item.message,
              ...item.related.flatMap((r) => [r.sourceId, r.customer ?? '', r.date]),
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
      const same = data.items.find((entry) => entry.id === selected);
      if (!same) this.reason = '';
      this.active.set(same ?? data.items[0] ?? null);
      requestAnimationFrame(() => {
        const list = document.getElementById('review-list');
        if (list) list.scrollTop = scroll;
      });
    } catch (error) {
      if (request === this.query) this.error.set(messageFor(error));
    }
  }

  canAllocate(item: ExceptionCase) {
    return item.related.some((record) => record.kind === 'payment' && record.remainingMinor !== '0');
  }

  remember(item: ExceptionCase) {
    this.context.queue = {
      workspace: this.id,
      selected: item.id,
      search: this.search,
      state: this.state,
      page: this.cases()?.page ?? 0,
      scroll: document.getElementById('review-list')?.scrollTop ?? 0,
    };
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
    if (this.active()?.id === item.id && !this.receipt) {
      this.focus('case-heading');
      return;
    }
    this.receipt = undefined;
    this.matched.set(null);
    this.focus('case-heading');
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
    this.receipt = undefined;
    this.saved.set('');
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
      if (this.active()?.id === active) {
        this.balancePreview.set({ proposalId: candidate.id, value });
        this.focus('proposal-preview');
      }
    } catch (error) {
      await this.recover(error);
      this.focus('review-error');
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
      const decision = await this.api.review(
        this.id,
        item.sourceExceptionId,
        this.key.for([item.sourceExceptionId, command]),
        command,
      );
      this.key.clear();
      this.matched.set(null);
      this.context.operator = command.actor;
      if (action === 'CONFIRM' && candidate && preview && decision.settlementId) {
        const records = new Map(item.related.map((r) => [r.id, r]));
        const lines = candidate.lines.map((line) => ({
          ...line,
          currency: records.get(line.paymentId)?.currency ?? '',
          paymentSourceId: records.get(line.paymentId)?.sourceId ?? 'Payment',
          invoiceSourceId: records.get(line.invoiceId)?.sourceId ?? 'Invoice',
        }));
        this.receipt = { workspace: this.id, settlement: { lines }, balances: preview.value };
      }
      this.balancePreview.set(null);
      this.advice.set(null);
      this.reason = '';
      await this.load(this.cases()?.page ?? 0);
      this.saved.set(
        action === 'CONFIRM'
          ? 'Proposal confirmed and allocation committed.'
          : 'Review decision recorded.',
      );
      if (this.receipt) this.focus('receipt');
    } catch (error) {
      await this.recover(error);
      this.focus('review-error');
    } finally {
      this.busy.set(false);
    }
  }
}
