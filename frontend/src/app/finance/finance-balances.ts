import { DatePipe } from '@angular/common';
import { Component, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';

import { Kind, messageFor, Page } from '../shared/api';
import { LabelPipe, MinorPipe, Pagination, Status } from '../shared/presentation';
import { Balance, FinanceApi, Settlement, workspaceId } from './finance-api';
import { FinanceLines } from './finance-tables';

@Component({
  imports: [DatePipe, FormsModule, RouterLink, LabelPipe, MinorPipe, Pagination, Status, FinanceLines],
  template: `
    <section
      class="panel"
      [attr.aria-label]="kind === 'invoice' ? 'Invoice balances' : 'Payment balances'"
    >
      <div class="panel-header">
        <h2>{{ kind === 'invoice' ? 'Invoice balances' : 'Payment balances' }}</h2>
      </div>
      <form class="inset finance-filters" (ngSubmit)="load(0)">
        <label class="field"
          >Search source or customer ID<input
            type="search"
            name="search"
            maxlength="256"
            [(ngModel)]="search"
        /></label>
        <label class="field"
          >Financial status<select name="status" [(ngModel)]="status">
            <option value="">All statuses</option>
            <option value="AVAILABLE">Positive balance (including partial)</option>
            <option [value]="kind === 'invoice' ? 'OUTSTANDING' : 'UNAPPLIED'">
              {{ kind === 'invoice' ? 'Outstanding' : 'Unapplied' }}
            </option>
            <option value="PARTIAL">Partial</option>
            <option [value]="kind === 'invoice' ? 'SETTLED' : 'ALLOCATED'">
              {{ kind === 'invoice' ? 'Settled' : 'Allocated' }}
            </option>
          </select></label
        >
        <button class="button" type="submit">Apply filters</button>
      </form>
      @if (records(); as data) {
        @if (data.items.length) {
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th scope="col">Source ID</th>
                  <th scope="col">Namespace</th>
                  <th scope="col">Customer</th>
                  <th scope="col">Date</th>
                  <th scope="col">Original</th>
                  <th scope="col">Remaining</th>
                  <th scope="col">Status</th>
                </tr>
              </thead>
              <tbody>
                @for (record of data.items; track record.id) {
                  <tr>
                    <th scope="row">
                      <a routerLink="." [queryParams]="{ record: record.id }">{{ record.sourceId }}</a>
                    </th>
                    <td>{{ record.sourceNamespace }}</td>
                    <td>{{ record.customer || '—' }}</td>
                    <td>{{ record.date }}</td>
                    <td>{{ record.totalMinor | minor: record.currency }}</td>
                    <td>{{ record.remainingMinor | minor: record.currency }}</td>
                    <td><app-status [value]="record.status" /></td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
          <app-pagination
            [page]="data.page"
            [size]="data.size"
            [total]="data.total"
            (pageChange)="load($event)"
          />
        } @else {
          <p class="inset hint">No records match these filters.</p>
        }
      } @else if (!error()) {
        <p class="inset hint" role="status">Loading balances…</p>
      }
    </section>
    @if (error()) {
      <p class="notice danger" role="alert">{{ error() }}</p>
    }
    @if (detail(); as selected) {
      <section class="panel" aria-labelledby="balance-detail">
        <div class="panel-header">
          <h2 id="balance-detail">{{ selected.balance.sourceId }}</h2>
          @if (selected.balance.remainingMinor !== '0') {
            <a
              class="button compact"
              [routerLink]="['../allocate']"
              [queryParams]="selection(selected.balance)"
              >Allocate this record</a
            >
          } @else {
            <a class="button compact" routerLink="../audit">Open audit history</a>
          }
        </div>
        <div class="inset form-stack">
          <p>
            {{ selected.balance.kind | label }} · {{ selected.balance.date }} ·
            {{ selected.balance.remainingMinor | minor: selected.balance.currency }} remaining
          </p>
          @if (selected.balance.reference) {
            <p>Invoice reference {{ selected.balance.reference }}</p>
          }
          <a [href]="api.url(id) + '/imports/' + selected.balance.importId + '/source'" download
            >Download source CSV (record {{ selected.balance.sourceRecord }})</a
          >
          @if (selected.history.items.length) {
            @for (activity of selected.history.items; track activity.id) {
              <details>
                <summary>
                  {{ activity.type | label }} · {{ activity.createdAt | date: 'medium' }} ·
                  {{ activity.actor }}
                </summary>
                <p>{{ activity.reason }}</p>
                <app-finance-lines
                  [workspace]="id"
                  [lines]="activity.lines"
                  [records]="[selected.balance]"
                />
              </details>
            }
            <app-pagination
              [page]="selected.history.page"
              [size]="selected.history.size"
              [total]="selected.history.total"
              (pageChange)="open(selected.balance.id, $event)"
            />
          } @else {
            <p class="hint">No allocation history for this record.</p>
          }
        </div>
      </section>
    }
  `,
})
export class FinanceBalances {
  protected readonly api = inject(FinanceApi);
  private readonly route = inject(ActivatedRoute);
  private readonly destroy = inject(DestroyRef);
  readonly id = workspaceId();
  readonly kind = this.route.snapshot.data['kind'] as Kind;
  readonly records = signal<Page<Balance> | null>(null);
  readonly detail = signal<{ balance: Balance; history: Page<Settlement> } | null>(null);
  readonly error = signal('');
  search = '';
  status = '';
  private request = 0;
  private selectionRequest = 0;

  constructor() {
    this.status = this.route.snapshot.queryParamMap.get('status') === 'AVAILABLE' ? 'AVAILABLE' : '';
    void this.load(0);
    this.route.queryParamMap.pipe(takeUntilDestroyed(this.destroy)).subscribe((parameters) => {
      const id = parameters.get('record');
      if (id) void this.open(id);
      else {
        this.selectionRequest++;
        this.detail.set(null);
      }
    });
  }

  async load(page: number) {
    const request = ++this.request;
    try {
      const result = await this.api.records(this.id, this.kind, this.search, this.status, page);
      if (request === this.request) this.records.set(result);
    } catch (error) {
      if (request === this.request) this.error.set(messageFor(error));
    }
  }

  async open(id: string, page = 0) {
    const request = ++this.selectionRequest;
    try {
      const detail = await this.api.record(this.id, id, page);
      if (request === this.selectionRequest) this.detail.set(detail);
    } catch (error) {
      if (request === this.selectionRequest) this.error.set(messageFor(error));
    }
  }

  selection(balance: Balance) {
    return { [balance.kind]: balance.id };
  }
}
