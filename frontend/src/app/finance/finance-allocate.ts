import { PaymentReview } from './payment-review';
import { Component, inject, signal, OnDestroy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';

import { Kind, messageFor, Page } from '../shared/api';
import { LabelPipe, MinorPipe, Pagination } from '../shared/presentation';
import {
  AllocationContext,
  PaymentContext,
  PaymentDecision,
  AllocationLine,
  Balance,
  balanceConflict,
  BalancePreview,
  Settlement,
  ExceptionCase,
  FinanceApi,
  RequestKey,
  workspaceId,
} from './finance-api';
import { FinanceChanges } from './finance-tables';

interface DraftLine {
  id: number;
  payment: string;
  invoice: string;
  amount: string;
}

export function decimalToMinor(value: string): string | null {
  const match = /^(\d{1,17})(?:\.(\d{1,2}))?$/.exec(value.trim());
  if (!match) return null;
  const amount = BigInt(match[1]) * 100n + BigInt((match[2] ?? '').padEnd(2, '0'));
  return amount > 0n && amount <= 9223372036854775807n ? amount.toString() : null;
}

@Component({
  host: {
    '(window:beforeunload)': 'warnDraft($event)',
    '(input)': 'edited = true',
  },
  imports: [FormsModule, PaymentReview, RouterLink, LabelPipe, MinorPipe, Pagination, FinanceChanges],
  template: `
    <section class="panel" aria-labelledby="allocation-heading">
      <div class="panel-header">
        <h2 id="allocation-heading">
          {{ focusPayment() ? 'Match a payment manually' : 'Manual allocation' }}
        </h2>
      </div>
      <div class="inset form-stack">
        @if (hasDraft()) {
          <p class="hint">Unsaved allocation draft. Preview and confirm it before closing this tab.</p>
        }
        @if (restored()) {
          <p class="notice" role="status">
            We kept your draft. Preview the balances again before saving.
          </p>
        }
        @if (origin() || (!advanced() && error())) {
          <a routerLink="../exceptions">Back to payments to review</a>
        }
        @if (focusPayment(); as context) {
          @let payment = context.payment;
          <div class="manual-focus">
            <h2>Where should this {{ payment.remainingMinor | minor: payment.currency }} go?</h2>
            <p>
              <strong>{{ context.customer || 'Customer unknown' }}</strong> · {{ payment.sourceId }} ·
              {{ payment.date }}
            </p>
            <strong class="cash"
              >{{ payment.remainingMinor | minor: payment.currency }} available</strong
            >
          </div>
          @if (!advanced()) {
            <h3>Open invoices for {{ context.customer || 'this payment' }} · {{ payment.currency }}</h3>
            @if (eligible(); as page) {
              @if (!page.total) {
                <div class="step">
                  <img src="reviewed.svg" width="46" height="46" alt="" />
                  <div>
                    <h3>No outstanding invoices</h3>
                    <p>
                      {{
                        context.invoices && !context.openInvoices
                          ? 'All invoices for this customer in ' + payment.currency + ' are paid.'
                          : 'No eligible invoices were found for this customer and currency.'
                      }}
                    </p>
                  </div>
                </div>
                @if (context.token) {
                  <app-payment-review
                    [payment]="context"
                    [primary]="true"
                    [reviewer]="actor"
                    [disabled]="busy()"
                    (saved)="left($event)"
                    (stale)="stalePayment()"
                  />
                }
              } @else {
                @let line = lines()[0];
                <div class="invoice-choices">
                  @for (invoice of focusedInvoices(line.invoice); track invoice.id) {
                    <label class="invoice-choice" [class.chosen]="line.invoice === invoice.id">
                      <input
                        type="radio"
                        name="openInvoice"
                        [value]="invoice.id"
                        [ngModel]="line.invoice"
                        [disabled]="busy()"
                        (ngModelChange)="chooseInvoice($event)"
                      />
                      <span
                        ><strong>{{ invoice.sourceId }}</strong> · {{ invoice.date }} ·
                        {{ invoice.sourceNamespace }}</span
                      >
                      <strong>{{ invoice.remainingMinor | minor: invoice.currency }} outstanding</strong>
                    </label>
                  }
                </div>
                <app-pagination
                  [page]="page.page"
                  [size]="page.size"
                  [total]="page.total"
                  label="Open invoices"
                  (pageChange)="invoices(context, $event)"
                />
                <div class="finance-actions">
                  <label class="field"
                    >Amount<input
                      inputmode="decimal"
                      maxlength="21"
                      placeholder="0.00"
                      [disabled]="busy()"
                      [ngModel]="line.amount"
                      (ngModelChange)="line.amount = $event; invalidate()"
                  /></label>
                  <button
                    class="button"
                    [class.primary]="!review()"
                    [disabled]="busy() || !line.invoice"
                    (click)="preview()"
                  >
                    Preview balances
                  </button>
                </div>
              }
            } @else if (!error()) {
              <p role="status">Checking open invoices…</p>
            }
            <div class="finance-actions">
              <button class="link" [disabled]="busy()" (click)="expand()">Search other invoices</button>
              <button class="link" [disabled]="busy()" (click)="expand()">
                Split or use multiple payments
              </button>
            </div>
          }
        }
        @if (origin(); as item) {
          <details [open]="!!error() || !focusPayment()">
            <summary>Related invoices and payments</summary>
            @for (record of item.related; track record.id) {
              <p>
                {{ record.kind | label }} {{ record.sourceId }} ·
                {{ record.remainingMinor | minor: record.currency }} remaining
              </p>
            }
          </details>
        }
        @if (advanced()) {
          <p class="hint">Splitting a payment? Add one line per invoice. All lines save together.</p>
          <details [open]="searchOpen()">
            <summary>Search available balances</summary>
            <div class="detail-grid">
              <div>
                <form class="finance-filters" (ngSubmit)="lookup('payment')">
                  <label class="field"
                    >Find payments<input
                      type="search"
                      name="paymentSearch"
                      maxlength="256"
                      [(ngModel)]="paymentSearch"
                  /></label>
                  <button class="button" type="submit">Find payments</button>
                </form>
                @if (pages.payment(); as page) {
                  <app-pagination
                    [page]="page.page"
                    [size]="page.size"
                    [total]="page.total"
                    label="Available payments"
                    (pageChange)="lookup('payment', true, $event)"
                  />
                }
              </div>
              <div>
                <form class="finance-filters" (ngSubmit)="lookup('invoice')">
                  <label class="field"
                    >Find invoices<input
                      type="search"
                      name="invoiceSearch"
                      maxlength="256"
                      [(ngModel)]="invoiceSearch"
                  /></label>
                  <button class="button" type="submit">Find invoices</button>
                </form>
                @if (pages.invoice(); as page) {
                  <app-pagination
                    [page]="page.page"
                    [size]="page.size"
                    [total]="page.total"
                    label="Available invoices"
                    (pageChange)="lookup('invoice', true, $event)"
                  />
                }
              </div>
            </div>
          </details>
          @if (lookupStatus()) {
            <p class="hint" role="status">{{ lookupStatus() }}</p>
          }
          @for (line of lines(); track line.id; let index = $index) {
            <fieldset class="finance-fieldset" [disabled]="busy()">
              <legend>Line {{ index + 1 }}</legend>
              <div class="field-grid finance-lines">
                <label class="field"
                  >Payment
                  <select [ngModel]="line.payment" (ngModelChange)="line.payment = $event; invalidate()">
                    <option value="">Select payment</option>
                    @for (record of options('payment', line.payment); track record.id) {
                      <option [value]="record.id">
                        {{ record.sourceId }} · {{ record.customer || 'No customer' }} ·
                        {{ record.date }} · {{ record.sourceNamespace }} ·
                        {{ record.remainingMinor | minor: record.currency }}
                      </option>
                    }
                  </select>
                </label>
                <label class="field"
                  >Invoice
                  <select [ngModel]="line.invoice" (ngModelChange)="line.invoice = $event; invalidate()">
                    <option value="">Select invoice</option>
                    @for (record of options('invoice', line.invoice); track record.id) {
                      <option [value]="record.id">
                        {{ record.sourceId }} · {{ record.customer || 'No customer' }} ·
                        {{ record.date }} · {{ record.sourceNamespace }} ·
                        {{ record.remainingMinor | minor: record.currency }}
                      </option>
                    }
                  </select>
                </label>
                <label class="field"
                  >Amount<input
                    inputmode="decimal"
                    maxlength="21"
                    placeholder="0.00"
                    [ngModel]="line.amount"
                    (ngModelChange)="line.amount = $event; invalidate()"
                /></label>
                @if (lines().length > 1) {
                  <button
                    class="button compact"
                    type="button"
                    [attr.aria-label]="'Remove line ' + (index + 1)"
                    [disabled]="lines().length === 1"
                    (click)="remove(line.id)"
                  >
                    Remove
                  </button>
                }
              </div>
            </fieldset>
          }
          <div class="finance-actions">
            <button
              type="button"
              class="button"
              [disabled]="busy() || lines().length >= 200"
              (click)="add()"
            >
              Add line
            </button>
            <button
              type="button"
              class="button"
              [class.primary]="!review()"
              [disabled]="busy()"
              (click)="preview()"
            >
              Preview balances
            </button>
          </div>
        }
        @if (review(); as data) {
          <h3 tabindex="-1" id="manual-preview">Check remaining balances</h3>
          <app-finance-changes [value]="data" />
          <form class="form-stack" (ngSubmit)="commit()">
            <div class="field-grid">
              <label class="field"
                >Reviewed by<input name="actor" maxlength="120" [(ngModel)]="actor" required
              /></label>
              <label class="field"
                >Allocation reason<textarea
                  name="reason"
                  rows="2"
                  maxlength="2000"
                  [(ngModel)]="reason"
                  required
                ></textarea>
              </label>
            </div>
            <button
              class="button primary"
              type="submit"
              [disabled]="busy() || !actor.trim() || !reason.trim()"
            >
              Confirm allocation group
            </button>
          </form>
        }
        @if (busy()) {
          <p role="status">{{ review() ? 'Saving allocation…' : 'Checking balances…' }}</p>
        }
        @if (error()) {
          <p class="notice danger" role="alert">{{ error() }}</p>
        }
        @if (saved()) {
          @if (posted(); as result) {
            @for (line of result.settlement.lines; track $index) {
              <p>
                {{ line.amountMinor | minor: line.currency }} applied from {{ line.paymentSourceId }} to
                {{ line.invoiceSourceId }}
              </p>
            }
            <app-finance-changes [value]="result.balances" [committed]="true" />
          }
          <p class="notice success" role="status">
            Allocation committed. <a routerLink="../audit">View history</a>
          </p>
        }
      </div>
    </section>
  `,
})
export class FinanceAllocate implements OnDestroy {
  private basis = '';
  readonly restored = signal(false);
  private readonly api = inject(FinanceApi);
  private readonly router = inject(Router);
  private readonly context = inject(AllocationContext);
  readonly focusPayment = signal<PaymentContext | null>(null);
  readonly eligible = signal<Page<Balance> | null>(null);
  readonly advanced = signal(!inject(ActivatedRoute).snapshot.queryParamMap.has('case'));
  private invoiceRequest = 0;
  readonly origin = signal<ExceptionCase | null>(null);
  readonly pages = {
    payment: signal<Page<Balance> | null>(null),
    invoice: signal<Page<Balance> | null>(null),
  };
  private readonly route = inject(ActivatedRoute);
  private readonly id = workspaceId();
  private readonly key = new RequestKey();
  private readonly retained = new Map<string, Balance>();

  private readonly lookupVersion = { payment: 0, invoice: 0 };
  private nextId = 1;
  readonly lines = signal<DraftLine[]>([this.emptyLine()]);
  readonly review = signal<BalancePreview | null>(null);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly posted = signal<{ settlement: Settlement; balances: BalancePreview } | undefined>(undefined);
  readonly saved = signal(false);
  readonly searchOpen = signal(true);
  readonly lookupStatus = signal('');
  actor = this.context.operator;
  reason = '';
  paymentSearch = '';
  invoiceSearch = '';

  constructor() {
    const caseId = this.route.snapshot.queryParamMap.get('case');
    if (caseId) {
      void this.fromCase(caseId);
      return;
    }
    this.expand();
    for (const kind of ['payment', 'invoice'] as const) {
      const selected = this.route.snapshot.queryParamMap.get(kind);
      if (selected) void this.prefill(kind, selected);
    }
  }

  edited = false;

  hasDraft() {
    return (
      !this.saved() &&
      (this.restored() || this.edited) &&
      (!!this.reason.trim() || this.lines().some((line) => line.amount.trim().length > 0))
    );
  }

  warnDraft(event: BeforeUnloadEvent) {
    if (this.hasDraft()) event.preventDefault();
  }

  ngOnDestroy() {
    const item = this.origin();
    if (!item || !this.basis || this.busy() || this.saved()) return;
    const ids = new Set(this.lines().flatMap((l) => [l.payment, l.invoice]));
    this.context.editor = {
      caseId: item.id,
      basis: this.basis,
      actor: this.actor,
      reason: this.reason,
      lines: this.lines().map((l) => ({ payment: l.payment, invoice: l.invoice, amount: l.amount })),
      records: [...this.retained.values()].filter((r) => ids.has(r.id)),
    };
  }
  private async fromCase(caseId: string) {
    this.busy.set(true);
    const draft = this.context.draft;
    this.context.draft = undefined;
    try {
      const snapshot = await this.api.current(this.id);
      const item = snapshot.conditions.find((entry) => entry.id === caseId);
      if (!item || !item.related.some((r) => r.kind === 'payment' && r.remainingMinor !== '0')) {
        this.error.set('This payment has changed. Return to Review to check the latest balances.');
        return;
      }
      this.origin.set(item);
      if (draft?.workspace === this.id && draft.caseId === caseId) {
        this.actor = draft.actor;
        this.reason = draft.reason;
      }
      const eligible = item.related.filter((r) => r.remainingMinor !== '0');
      for (const record of eligible) this.retained.set(record.id, record);
      // Restore typing only for the same financial and review evidence. Never restore a preview.
      this.basis = JSON.stringify([
        this.id,
        snapshot.revision,
        snapshot.latestRunId,
        snapshot.reviews,
        snapshot.imports,
        item.category,
        item.related.map((r) => r.id),
      ]);
      const previous = this.context.editor;
      this.context.editor = undefined;
      if (previous?.caseId === caseId && previous.basis === this.basis) {
        for (const record of previous.records) this.retained.set(record.id, record);
        this.actor = draft?.actor || previous.actor;
        this.reason = draft?.reason || previous.reason;
        this.lines.set(previous.lines.map((line) => ({ ...line, id: this.nextId++ })));
        this.restored.set(true);
      } else {
        const proposal = item.proposals.length === 1 ? item.proposals[0] : undefined;
        if (proposal && !proposal.decision && item.category !== 'COMPETING_REFERENCES') {
          this.lines.set(
            proposal.lines.map((line) => ({
              id: this.nextId++,
              payment: line.paymentId,
              invoice: line.invoiceId,
              amount:
                line.amountMinor.padStart(3, '0').slice(0, -2) +
                '.' +
                line.amountMinor.slice(-2).padStart(2, '0'),
            })),
          );
          this.searchOpen.set(false);
        } else {
          const payments = eligible.filter((r) => r.kind === 'payment');
          const invoices = eligible.filter((r) => r.kind === 'invoice');
          const line = this.emptyLine();
          if (payments.length === 1) line.payment = payments[0].id;
          if (
            invoices.length === 1 &&
            item.status === 'ACTIONABLE' &&
            item.category !== 'COMPETING_REFERENCES'
          )
            line.invoice = invoices[0].id;
          this.lines.set([line]);
        }
      }
      const payments = eligible.filter((r) => r.kind === 'payment');
      const selected = payments.length === 1 ? snapshot.paymentContexts[payments[0].id] : null;
      if (
        selected &&
        this.lines().length === 1 &&
        selected.payment.id === this.lines()[0].payment &&
        selected.customer
      ) {
        this.focusPayment.set(selected);
        this.advanced.set(false);
        await this.invoices(selected, 0);
      } else this.expand();
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.busy.set(false);
    }
  }

  async invoices(context: PaymentContext, page: number) {
    const version = ++this.invoiceRequest;
    try {
      const records = await this.api.eligible(this.id, context.payment.id, page);
      if (this.invoiceRequest !== version) return;
      for (const r of records.items) this.retained.set(r.id, r);
      this.eligible.set(records);
    } catch (error) {
      this.error.set(messageFor(error));
    }
  }
  focusedInvoices(id: string) {
    const page = this.eligible()?.items ?? [];
    const selected = this.retained.get(id);
    return selected && !page.some((r) => r.id === id) ? [selected, ...page] : page;
  }
  chooseInvoice(id: string) {
    const line = this.lines()[0];
    if (line.invoice !== id) line.amount = '';
    line.invoice = id;
    this.invalidate();
  }
  expand() {
    this.advanced.set(true);
    this.focusPayment.set(null);
    this.searchOpen.set(true);
    this.invalidate();
    void this.lookup('payment', false);
    void this.lookup('invoice', false);
  }
  async left(result: PaymentDecision) {
    this.basis = '';
    this.context.notice = result.sourceId + ' left unapplied. Your review is saved.';
    await this.router.navigate(['../exceptions'], { relativeTo: this.route });
  }
  async stalePayment() {
    this.basis = '';
    const id = this.origin()?.id;
    this.focusPayment.set(null);
    this.eligible.set(null);
    if (id) await this.fromCase(id);
    if (!this.error())
      this.error.set(
        'Matching options changed. Check the updated payment and invoices before deciding again.',
      );
  }
  add() {
    this.searchOpen.set(true);
    this.lines.update((rows) => [...rows, this.emptyLine()]);
    this.invalidate();
  }
  remove(id: number) {
    this.lines.update((rows) => rows.filter((row) => row.id !== id));
    this.invalidate();
  }
  invalidate() {
    this.review.set(null);
    this.error.set('');
    this.saved.set(false);
  }

  options(kind: Kind, id: string): Balance[] {
    const visible = this.pages[kind]()?.items ?? [];
    const selected = this.retained.get(id);
    return selected && !visible.some((record) => record.id === id) ? [selected, ...visible] : visible;
  }

  async lookup(kind: Kind, announce = true, page = 0) {
    const version = ++this.lookupVersion[kind];
    if (announce) {
      this.searchOpen.set(true);
      this.lookupStatus.set('');
    }
    try {
      const result = await this.api.records(
        this.id,
        kind,
        kind === 'payment' ? this.paymentSearch : this.invoiceSearch,
        'AVAILABLE',
        page,
      );
      if (this.lookupVersion[kind] !== version) return;
      for (const item of result.items) this.retained.set(item.id, item);
      this.pages[kind].set(result);
      if (announce)
        this.lookupStatus.set(
          `${result.total} available ${kind}s. Narrow the search by source or customer ID.`,
        );
    } catch (error) {
      if (this.lookupVersion[kind] !== version) return;
      this.pages[kind].set(null);
      this.error.set(messageFor(error));
    }
  }

  private async recover(error: unknown) {
    if (!balanceConflict(error)) {
      this.error.set(messageFor(error));
      return;
    }
    this.basis = '';
    this.review.set(null);
    this.lookupStatus.set('');
    const ids = new Set(this.lines().flatMap((line) => [line.payment, line.invoice]));
    for (const record of this.origin()?.related ?? []) ids.add(record.id);
    try {
      const selected = [...ids].filter(Boolean);
      const fresh = new Map<string, Balance>();
      for (let i = 0; i < selected.length; i += 400) {
        for (const record of await this.api.balances(this.id, selected.slice(i, i + 400))) {
          fresh.set(record.id, record);
          this.retained.set(record.id, record);
        }
      }
      this.origin.update(
        (item) => item && { ...item, related: item.related.map((r) => fresh.get(r.id) ?? r) },
      );
      this.lines.update((rows) =>
        rows.map((row) => ({
          ...row,
          payment: fresh.get(row.payment)?.remainingMinor === '0' ? '' : row.payment,
          invoice: fresh.get(row.invoice)?.remainingMinor === '0' ? '' : row.invoice,
        })),
      );
      const context = this.focusPayment();
      if (context) {
        const state = await this.api.current(this.id);
        const updated = state.paymentContexts[context.payment.id];
        if (updated && !updated.reviewed) {
          this.focusPayment.set(updated);
          await this.invoices(updated, 0);
        } else {
          this.focusPayment.set(null);
          this.error.set('This payment has changed. Return to Review to check its status.');
        }
      } else await Promise.all([this.lookup('payment', false), this.lookup('invoice', false)]);
      if (!this.error())
        this.error.set(
          'The amount exceeds a balance or the workspace changed. Check the updated selections and preview again before confirming.',
        );
    } catch (refreshError) {
      this.error.set('Balances could not be refreshed. ' + messageFor(refreshError));
    }
  }

  async preview() {
    if (this.busy()) return;
    this.invalidate();
    const lines = this.validLines();
    if (!lines) return;
    this.busy.set(true);
    try {
      this.restored.set(false);
      this.review.set(await this.api.preview(this.id, lines));
      requestAnimationFrame(() => document.getElementById('manual-preview')?.focus());
    } catch (error) {
      await this.recover(error);
    } finally {
      this.busy.set(false);
    }
  }

  async commit() {
    if (this.busy()) return;
    const preview = this.review();
    const lines = this.validLines();
    if (!preview || !lines || !this.actor.trim() || !this.reason.trim()) return;
    this.error.set('');
    this.busy.set(true);
    const actor = this.actor.trim();
    const reason = this.reason.trim();
    try {
      this.basis = '';
      const source = this.origin()?.sourceExceptionId ?? null;
      const settlement = await this.api.allocate(
        this.id,
        this.key.for([preview.revision, preview.paymentReviewVersion, lines, actor, reason, source]),
        preview.revision,
        lines,
        actor,
        reason,
        source,
        preview.paymentReviewVersion,
      );
      this.key.clear();
      this.review.set(null);
      this.lines.set([this.emptyLine()]);
      this.reason = '';
      this.saved.set(true);
      this.posted.set({ settlement, balances: preview });
      this.context.operator = actor;
      if (this.origin()) {
        this.context.receipt = { workspace: this.id, settlement, balances: preview };
        await this.router.navigate(['../exceptions'], { relativeTo: this.route });
        return;
      }
      await Promise.all([this.lookup('payment', false), this.lookup('invoice', false)]);
    } catch (error) {
      await this.recover(error);
    } finally {
      this.busy.set(false);
    }
  }

  private async prefill(kind: Kind, id: string) {
    try {
      const { balance } = await this.api.record(this.id, id);
      if (
        balance.kind !== kind ||
        balance.remainingMinor === '0' ||
        this.busy() ||
        this.review() ||
        this.lines()[0][kind]
      )
        return;
      this.retained.set(id, balance);
      this.lines.update((rows) => [{ ...rows[0], [kind]: id }, ...rows.slice(1)]);
    } catch (error) {
      this.error.set(messageFor(error));
    }
  }

  private validLines(): AllocationLine[] | null {
    const requested: AllocationLine[] = [];
    for (const [index, line] of this.lines().entries()) {
      const amountMinor = decimalToMinor(line.amount);
      if (!line.payment || !line.invoice || amountMinor == null) {
        this.error.set(
          `Line ${index + 1} needs a payment, an invoice and a positive amount with at most two decimals.`,
        );
        return null;
      }
      requested.push({ paymentId: line.payment, invoiceId: line.invoice, amountMinor });
    }
    return requested;
  }

  private emptyLine(): DraftLine {
    return { id: this.nextId++, payment: '', invoice: '', amount: '' };
  }
}
