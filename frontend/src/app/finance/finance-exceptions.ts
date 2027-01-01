import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';

import { messageFor, Page } from '../shared/api';
import { PaymentReview } from './payment-review';
import { Desktop } from '../desktop';
import { Progress } from './persistent-workspace';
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
  PaymentDecision,
  PaymentContext,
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
    PaymentReview,
    FinanceChanges,
    FinanceLines,
  ],
  templateUrl: './finance-exceptions.html',
})
export class FinanceExceptions {
  readonly desktop = inject(Desktop);
  readonly id = workspaceId();
  readonly api = inject(FinanceApi);
  readonly current = signal<CurrentWork | null>(null);
  private readonly context = inject(AllocationContext);
  editingPayment = '';
  chosenPayment = '';
  showReviewed = false;

  payments(item: ExceptionCase) {
    const contexts = this.current()?.paymentContexts;
    return contexts
      ? item.related
          .filter((r) => r.kind === 'payment')
          .map((r) => contexts[r.id])
          .filter(Boolean)
      : [];
  }
  reviewed() {
    return Object.values(this.current()?.paymentContexts ?? {}).filter((p) => p.reviewed);
  }
  explanation(item: ExceptionCase, p: PaymentContext) {
    if (!p.token || !p.customer) return this.friendly(item.message);
    if (!p.openInvoices)
      return p.invoices
        ? 'This customer’s ' + p.payment.currency + ' invoices are fully paid.'
        : 'There are no ' + p.payment.currency + ' invoices for this customer yet.';
    if (item.category === 'UNAPPLIED_OVERPAYMENT')
      return 'The named invoices are paid. Check other open invoices before applying the rest.';
    return this.friendly(item.message);
  }
  async paymentSaved(decision?: PaymentDecision) {
    this.chosenPayment = this.editingPayment = '';
    this.reason = '';
    this.matched.set(null);
    this.receipt = undefined;
    this.saved.set('');
    if (decision) {
      this.actor = decision.actor;
      if (decision.action === 'REOPEN') {
        this.search = this.state = '';
        this.showReviewed = false;
      }
    }
    await this.load(this.cases()?.page ?? 0);
    if (!decision) {
      this.error.set(
        this.error() ||
          'This payment or its matching options changed. Check the refreshed records and decide again.',
      );
      this.focus('review-error');
      return;
    }
    if (decision.action === 'REOPEN') {
      const target = this.cases()?.items.find((i) => i.related.some((r) => r.id === decision.paymentId));
      if (target) this.active.set(target);
    }
    this.saved.set(
      decision.sourceId +
        (decision.action === 'REOPEN'
          ? ' reopened for review.'
          : ' left unapplied. Your review is saved.'),
    );
    this.focus('decision-saved');
  }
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
  recordName(item: ExceptionCase, id: string) {
    return item.related.find((r) => r.id === id)?.sourceId;
  }
  question(item: ExceptionCase, candidate: Proposal, index: number) {
    if (item.proposals.length !== 1 || candidate.lines.length !== 1) return 'Match ' + (index + 1);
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
    this.matched.set(null);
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
    this.showReviewed = !selected && this.route.snapshot.queryParamMap.has('reviewed');
    this.matched.set(null);
    if (selected) this.receipt = undefined;
    this.reason = '';
    this.active.set(null);
    this.cases.set(null);
    this.runs.set(null);
    this.balancePreview.set(null);
    this.current.set(null);
    this.saved.set(this.context.notice);
    this.context.notice = '';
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
    this.chosenPayment = this.editingPayment = '';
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
              new LabelPipe().transform(item.category),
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
    this.matched.set(null);
    if (this.active()?.id === item.id && !this.receipt) {
      this.focus('case-heading');
      return;
    }
    this.receipt = undefined;
    this.focus('case-heading');
    this.chosenPayment = this.editingPayment = '';
    this.active.set(item);
    this.balancePreview.set(null);
    this.advice.set(null);
    this.reason = '';
    this.error.set('');
    this.saved.set('');
  }

  rankLabels(item: ExceptionCase, advice: AdvisoryRank) {
    return advice.ranked
      .map((id) => `match ${item.proposals.findIndex((candidate) => candidate.id === id) + 1}`)
      .join(', ');
  }

  readonly mode = signal<string>('');

  async inspectAdvice(open: boolean) {
    if (!open) return;
    this.mode.set('');
    this.advice.set(null);
    try {
      this.mode.set((await this.api.mode(this.id)).mode);
    } catch {
      this.mode.set('unavailable');
    }
  }

  async requestAdvice(mode: string) {
    const item = this.active();
    if (
      !item?.sourceExceptionId ||
      this.advising() ||
      this.busy() ||
      this.run ||
      item.reviewState !== 'OPEN'
    )
      return;
    this.advising.set(true);
    this.advice.set(null);
    this.error.set('');
    try {
      const result = await this.api.advice(this.id, item.sourceExceptionId, mode);
      if (this.active() === item && result.ranked.every((id) => item.proposals.some((p) => p.id === id)))
        this.advice.set(result);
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
      paymentReviewVersion: action === 'CONFIRM' ? preview?.value.paymentReviewVersion : undefined,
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
      this.saved.set(action === 'CONFIRM' ? '' : 'Review decision recorded.');
      if (this.receipt) this.focus('receipt');
    } catch (error) {
      await this.recover(error);
      this.focus('review-error');
    } finally {
      this.busy.set(false);
    }
  }
}
