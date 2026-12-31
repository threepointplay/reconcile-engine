import { Component, input } from '@angular/core';
import { RouterLink } from '@angular/router';

import { LabelPipe, MinorPipe } from '../shared/presentation';
import { AllocationLine, Balance, BalancePreview, PostedLine } from './finance-api';

@Component({
  selector: 'app-finance-changes',
  imports: [LabelPipe, MinorPipe],
  template: `
    <div class="table-scroll">
      <table class="numeric">
        <caption class="sr-only">
          {{
            committed() ? 'Balances at commitment' : 'Allocation balance preview'
          }}
        </caption>
        <thead>
          <tr>
            <th scope="col">Record</th>
            <th scope="col">Type</th>
            <th scope="col">Before</th>
            <th scope="col">After</th>
          </tr>
        </thead>
        <tbody>
          @for (change of value().balances; track change.id) {
            <tr>
              <th scope="row">{{ change.sourceId }}</th>
              <td>{{ change.kind | label }}</td>
              <td>{{ change.beforeMinor | minor: change.currency }}</td>
              <td>{{ change.afterMinor | minor: change.currency }}</td>
            </tr>
          }
        </tbody>
      </table>
    </div>
  `,
})
export class FinanceChanges {
  readonly value = input.required<BalancePreview>();
  readonly committed = input(false);
}

@Component({
  selector: 'app-finance-lines',
  imports: [MinorPipe, RouterLink],
  template: `
    <div class="table-scroll">
      <table>
        <caption class="sr-only">
          Allocation lines
        </caption>
        <thead>
          <tr>
            <th scope="col">Payment</th>
            <th scope="col">Invoice</th>
            <th scope="col">Amount</th>
          </tr>
        </thead>
        <tbody>
          @for (line of lines(); track line.paymentId + line.invoiceId) {
            <tr>
              <td>
                <a
                  [routerLink]="['/workspaces', workspace(), 'payments']"
                  [queryParams]="{ record: line.paymentId }"
                >
                  {{ label(line.paymentId, line.paymentSourceId) }}</a
                >
              </td>
              <td>
                <a
                  [routerLink]="['/workspaces', workspace(), 'invoices']"
                  [queryParams]="{ record: line.invoiceId }"
                >
                  {{ label(line.invoiceId, line.invoiceSourceId) }}</a
                >
              </td>
              <td>{{ line.amountMinor | minor: line.currency ?? currency(line.paymentId) }}</td>
            </tr>
          }
        </tbody>
      </table>
    </div>
  `,
})
export class FinanceLines {
  readonly lines = input.required<(AllocationLine & Partial<PostedLine>)[]>();
  readonly workspace = input.required<string>();
  readonly records = input<Balance[]>([]);

  label(id: string, sourceId?: string) {
    return sourceId ?? this.records().find((record) => record.id === id)?.sourceId ?? id;
  }
  currency(id: string) {
    return this.records().find((record) => record.id === id)?.currency;
  }
}
