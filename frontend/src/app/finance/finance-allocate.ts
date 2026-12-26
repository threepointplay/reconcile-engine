import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';

import { Kind, messageFor } from '../shared/api';
import { MinorPipe } from '../shared/presentation';
import {
  AllocationLine,
  Balance,
  BalancePreview,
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
  imports: [FormsModule, RouterLink, MinorPipe, FinanceChanges],
  template: `
    <section class="panel" aria-labelledby="allocation-heading">
      <div class="panel-header"><h2 id="allocation-heading">Manual allocation</h2></div>
      <div class="inset form-stack">
        <p class="hint">
          Add one line per payment and invoice pair. A group commits together after you preview the
          balances.
        </p>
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
                      {{ record.sourceId }} · {{ record.sourceNamespace }} ·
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
                      {{ record.sourceId }} · {{ record.sourceNamespace }} ·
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
              <button
                class="button compact"
                type="button"
                [attr.aria-label]="'Remove line ' + (index + 1)"
                [disabled]="lines().length === 1"
                (click)="remove(line.id)"
              >
                Remove
              </button>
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
          <button type="button" class="button primary" [disabled]="busy()" (click)="preview()">
            Preview balances
          </button>
        </div>
        @if (review(); as data) {
          <app-finance-changes [value]="data" />
          <form class="form-stack" (ngSubmit)="commit()">
            <label class="field"
              >Operator ID<input name="actor" maxlength="120" [(ngModel)]="actor" required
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
          <p role="status">Checking allocation…</p>
        }
        @if (error()) {
          <p class="notice danger" role="alert">{{ error() }}</p>
        }
        @if (saved()) {
          <p class="notice success" role="status">
            Allocation committed. <a routerLink="../audit">Open audit history</a>
          </p>
        }
      </div>
    </section>
  `,
})
export class FinanceAllocate {
  private readonly api = inject(FinanceApi);
  private readonly route = inject(ActivatedRoute);
  private readonly id = workspaceId();
  private readonly key = new RequestKey();
  private readonly retained = new Map<string, Balance>();
  private readonly payments = signal<Balance[]>([]);
  private readonly invoices = signal<Balance[]>([]);
  private readonly lookupVersion = { payment: 0, invoice: 0 };
  private nextId = 1;
  readonly lines = signal<DraftLine[]>([this.emptyLine()]);
  readonly review = signal<BalancePreview | null>(null);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly saved = signal(false);
  readonly lookupStatus = signal('');
  actor = '';
  reason = '';
  paymentSearch = '';
  invoiceSearch = '';

  constructor() {
    void this.lookup('payment', false);
    void this.lookup('invoice', false);
    for (const kind of ['payment', 'invoice'] as const) {
      const selected = this.route.snapshot.queryParamMap.get(kind);
      if (selected) void this.prefill(kind, selected);
    }
  }

  add() {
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
    const visible = kind === 'payment' ? this.payments() : this.invoices();
    const selected = this.retained.get(id);
    return selected && !visible.some((record) => record.id === id) ? [selected, ...visible] : visible;
  }

  async lookup(kind: Kind, announce = true) {
    const version = ++this.lookupVersion[kind];
    try {
      const result = await this.api.records(
        this.id,
        kind,
        kind === 'payment' ? this.paymentSearch : this.invoiceSearch,
      );
      if (this.lookupVersion[kind] !== version) return;
      const available = result.items.filter((record) => record.remainingMinor !== '0');
      for (const item of available) this.retained.set(item.id, item);
      (kind === 'payment' ? this.payments : this.invoices).set(available);
      if (announce)
        this.lookupStatus.set(
          `${available.length} available ${kind}s shown. Narrow the search by source or customer ID.`,
        );
    } catch (error) {
      if (this.lookupVersion[kind] === version) this.error.set(messageFor(error));
    }
  }

  async preview() {
    this.invalidate();
    const lines = this.validLines();
    if (!lines) return;
    this.busy.set(true);
    try {
      this.review.set(await this.api.preview(this.id, lines));
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.busy.set(false);
    }
  }

  async commit() {
    const preview = this.review();
    const lines = this.validLines();
    if (!preview || !lines || !this.actor.trim() || !this.reason.trim()) return;
    this.error.set('');
    this.busy.set(true);
    const actor = this.actor.trim();
    const reason = this.reason.trim();
    try {
      await this.api.allocate(
        this.id,
        this.key.for([preview.revision, lines, actor, reason]),
        preview.revision,
        lines,
        actor,
        reason,
      );
      this.key.clear();
      this.review.set(null);
      this.lines.set([this.emptyLine()]);
      this.reason = '';
      this.saved.set(true);
      await Promise.all([this.lookup('payment', false), this.lookup('invoice', false)]);
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.busy.set(false);
    }
  }

  private async prefill(kind: Kind, id: string) {
    try {
      const { balance } = await this.api.record(this.id, id);
      if (balance.kind !== kind || balance.remainingMinor === '0') return;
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
