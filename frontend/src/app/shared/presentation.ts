import { Component, input, output, Pipe, PipeTransform } from '@angular/core';

export const jobStatuses = ['QUEUED', 'RUNNING', 'COMPLETED', 'FAILED'] as const;

export const reviewActions = {
  CONFIRM_ASSOCIATION: 'Confirm association',
  REJECT_CANDIDATE: 'Reject candidate',
  DEFER: 'Defer',
  REQUEST_EVIDENCE: 'Request evidence',
  REOPEN: 'Reopen',
  NOTE: 'Add note',
  APPLY_EXACT_MATCH: 'Apply exact settlement',
} as const;

@Pipe({ name: 'label' })
export class LabelPipe implements PipeTransform {
  transform(value: string | null | undefined): string {
    if (!value) {
      return '—';
    }
    const names: Record<string, string> = {
      REVIEW_CANDIDATE: 'Suggested match',
      AMBIGUOUS_GROUP: 'Multiple possible matches',
      UNAPPLIED_OVERPAYMENT: 'Overpayment',
      NO_CANDIDATES: 'No suggested match',
      REFERENCE_REVIEW: 'Invoice reference',
      COMPETING_REFERENCES: 'Competing payments',
      REFERENCE_UNRESOLVED: 'Check invoice reference',
    };
    if (names[value]) return names[value];
    const phrase = value.toLowerCase().replaceAll('_', ' ');
    return phrase[0].toUpperCase() + phrase.slice(1);
  }
}

/** Formats arbitrary-precision minor units without conversion through JavaScript Number. */
@Pipe({ name: 'minor' })
export class MinorPipe implements PipeTransform {
  transform(value: string | null, currency?: string | null): string {
    if (value === null) {
      return '—';
    }
    const amount = BigInt(value);
    const magnitude = amount < 0n ? -amount : amount;
    const whole = (magnitude / 100n).toLocaleString('en-CA');
    const cents = (magnitude % 100n).toString().padStart(2, '0');
    const sign = amount < 0n ? '−' : '';
    return `${currency ? currency + ' ' : ''}${sign}${whole}.${cents}`;
  }
}

@Component({
  selector: 'app-status',
  imports: [LabelPipe],
  template: `<span class="status" [attr.data-status]="value()">{{ value() | label }}</span>`,
})
export class Status {
  readonly value = input.required<string>();
}

@Component({
  selector: 'app-pagination',
  template: `
    @if (total() > size()) {
      <div class="pagination" [attr.aria-label]="label()" role="group">
        <span>{{ page() * size() + 1 }}–{{ end() }} of {{ total() }}</span>
        <button
          class="button quiet compact"
          type="button"
          [disabled]="page() === 0"
          (click)="pageChange.emit(page() - 1)"
        >
          Previous
        </button>
        <button
          class="button quiet compact"
          type="button"
          [disabled]="end() >= total()"
          (click)="pageChange.emit(page() + 1)"
        >
          Next
        </button>
      </div>
    }
  `,
})
export class Pagination {
  readonly page = input.required<number>();
  readonly size = input.required<number>();
  readonly total = input.required<number>();
  readonly label = input('Pagination');
  readonly pageChange = output<number>();

  end(): number {
    return Math.min((this.page() + 1) * this.size(), this.total());
  }
}
