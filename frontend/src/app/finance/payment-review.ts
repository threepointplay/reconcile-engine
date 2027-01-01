import { DatePipe } from '@angular/common';
import { Component, inject, signal, input, output, effect } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { messageFor, Page } from '../shared/api';
import { MinorPipe, Pagination } from '../shared/presentation';
import {
  AllocationContext,
  FinanceApi,
  PaymentContext,
  PaymentDecision,
  RequestKey,
  workspaceId,
} from './finance-api';

@Component({
  selector: 'app-payment-review',
  imports: [FormsModule, MinorPipe],
  template: `
    @if (!editing()) {
      <button
        class="button compact"
        [class.primary]="primary()"
        [disabled]="disabled()"
        (click)="begin()"
      >
        {{ payment().reviewed ? 'Reopen review' : 'Leave unapplied' }}
      </button>
    } @else {
      @let p = payment().payment;
      <form class="form-stack review-form" (ngSubmit)="submit()">
        <p>
          <strong>{{ p.sourceId }} · {{ p.remainingMinor | minor: p.currency }}</strong>
          {{
            payment().reviewed
              ? 'will return to the review list.'
              : 'will remain available to apply later.'
          }}
          No balances will change.
        </p>
        <div class="field-grid">
          <label class="field"
            >Reviewed by<input
              required
              name="reviewer"
              maxlength="120"
              [(ngModel)]="actor"
              [disabled]="saving()"
          /></label>
          <label class="field"
            >Reason
            <select required name="reason" [(ngModel)]="choice" [disabled]="saving()">
              <option value="">Choose a reason</option>
              @if (payment().reviewed) {
                <option>New information to check</option>
                <option>Previous review needs correction</option>
              } @else {
                <option>Waiting for an invoice</option>
                <option>Customer overpayment</option>
                <option>Need more payment details</option>
              }
              <option value="custom">Write a reason</option>
            </select>
          </label>
        </div>
        @if (choice === 'custom') {
          <label class="field"
            >Explanation<textarea
              required
              name="custom"
              maxlength="2000"
              [(ngModel)]="custom"
              [disabled]="saving()"
            ></textarea>
          </label>
        }
        <div class="finance-actions">
          <button
            class="button primary"
            [disabled]="saving() || disabled() || !actor.trim() || !reason()"
          >
            {{ saving() ? 'Saving review…' : payment().reviewed ? 'Confirm reopening' : 'Save review' }}
          </button>
          <button class="link" type="button" [disabled]="saving()" (click)="close()">Cancel</button>
        </div>
        @if (error()) {
          <p class="notice danger" role="alert">{{ error() }}</p>
        }
      </form>
    }
  `,
})
export class PaymentReview {
  private readonly api = inject(FinanceApi);
  private readonly context = inject(AllocationContext);
  private readonly workspace = workspaceId();
  private readonly key = new RequestKey();
  readonly payment = input.required<PaymentContext>();
  readonly primary = input(false);
  readonly reviewer = input('');
  readonly disabled = input(false);
  readonly saved = output<PaymentDecision>();
  readonly stale = output<void>();
  readonly editingChange = output<boolean>();
  readonly editing = signal(false);
  readonly saving = signal(false);
  readonly error = signal('');
  actor = '';
  choice = '';
  custom = '';
  begin() {
    this.choice = this.custom = '';
    this.actor = this.reviewer() || this.context.operator;
    this.error.set('');
    this.editing.set(true);
    this.editingChange.emit(true);
  }
  close() {
    this.editing.set(false);
    this.editingChange.emit(false);
  }
  reason() {
    return (this.choice === 'custom' ? this.custom : this.choice).trim();
  }
  async submit() {
    const { token, payment, reviewed } = this.payment();
    if (!token || this.disabled() || this.saving() || !this.actor.trim() || !this.reason()) return;
    const command = {
      token,
      action: reviewed ? ('REOPEN' as const) : ('LEAVE' as const),
      actor: this.actor.trim(),
      reason: this.reason(),
    };
    this.saving.set(true);
    this.error.set('');
    try {
      const result = await this.api.paymentDecision(
        this.workspace,
        payment.id,
        this.key.for([payment.id, command]),
        command,
      );
      this.context.operator = result.actor;
      this.key.clear();
      this.close();
      this.saved.emit(result);
    } catch (error) {
      if ((error as { error?: { code?: string } })?.error?.code === 'STALE_REVIEW') {
        this.close();
        this.stale.emit();
      } else this.error.set(messageFor(error));
    } finally {
      this.saving.set(false);
    }
  }
}

@Component({
  selector: 'app-payment-history',
  imports: [RouterLink, MinorPipe, DatePipe, Pagination],
  template: `
    @if (history(); as events) {
      @if (events.total) {
        <h3>Payment reviews</h3>
        @for (d of events.items; track d.id) {
          <div class="history-event">
            <p>
              <strong
                >{{ d.action === 'LEAVE' ? 'Left unapplied' : 'Reopened' }} ·
                {{ d.remainingMinor | minor: d.currency }}</strong
              >
              ·
              <a routerLink="../payments" [queryParams]="{ record: d.paymentId }">{{ d.sourceId }}</a>
              {{ d.customer || '' }} · {{ d.sourceNamespace }}
            </p>
            <p>{{ d.reason }} · {{ d.actor }} · {{ d.createdAt | date: 'medium' }}</p>
          </div>
        }
        <app-pagination
          [page]="events.page"
          [size]="events.size"
          [total]="events.total"
          (pageChange)="load($event)"
        />
        <a routerLink="../exceptions" [queryParams]="{ reviewed: 'yes' }"
          >View or reopen reviewed payments</a
        >
      }
    }
    @if (error()) {
      <p role="alert">{{ error() }}</p>
    }
  `,
})
export class PaymentHistory {
  readonly payment = input<string>();
  readonly history = signal<Page<PaymentDecision> | null>(null);
  readonly error = signal('');
  private readonly api = inject(FinanceApi);
  private readonly workspace = workspaceId();
  private request = 0;
  constructor() {
    effect(() => {
      void this.load(0);
    });
  }
  async load(page: number) {
    const request = ++this.request;
    this.history.set(null);
    this.error.set('');
    try {
      const events = await this.api.paymentHistory(this.workspace, page, this.payment());
      if (request === this.request) this.history.set(events);
    } catch (e) {
      if (request === this.request) this.error.set(messageFor(e));
    }
  }
}
