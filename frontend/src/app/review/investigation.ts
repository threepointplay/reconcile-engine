import { AsyncPipe, KeyValuePipe } from '@angular/common';
import { Component, inject } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import {
  BehaviorSubject,
  combineLatest,
  debounceTime,
  distinctUntilChanged,
  map,
  startWith,
  switchMap,
} from 'rxjs';

import { ExceptionFilter, Kind, load, ReviewState, WorkspaceApi } from '../shared/api';
import { LabelPipe, MinorPipe, Pagination, Status } from '../shared/presentation';
import { RunContext } from '../runs/run-context';
import { ExceptionCase } from './exception-case';

@Component({
  selector: 'app-investigation',
  imports: [
    AsyncPipe,
    ExceptionCase,
    KeyValuePipe,
    LabelPipe,
    MinorPipe,
    Pagination,
    ReactiveFormsModule,
    RouterLink,
    Status,
  ],
  template: `
    <div class="section-heading investigation-heading">
      <div>
        <h2>Exception investigation</h2>
        <p>Inspect original records, candidate evidence, and review decisions.</p>
      </div>
    </div>
    <div class="investigation">
      <section class="panel queue" aria-labelledby="queue-heading">
        <header class="panel-header">
          <h3 id="queue-heading">Exception queue</h3>
          <button class="button compact" type="button" (click)="refresh.next()">Refresh</button>
        </header>
        <form class="queue-filters inset" [formGroup]="filters">
          <label class="field full"
            >Search record or reference
            <input type="search" formControlName="search" maxlength="120" placeholder="e.g. PAY-1001" />
          </label>
          <label class="field full"
            >Original outcome
            <select formControlName="category">
              <option value="">All outcomes</option>
              @if (context.summary$ | async; as summary) {
                @if (summary.state === 'ready') {
                  @for (category of summary.value.exceptionCategories | keyvalue; track category.key) {
                    <option [value]="category.key">
                      {{ category.key | label }} ({{ category.value }})
                    </option>
                  }
                }
              }
            </select>
          </label>
          <label class="field"
            >Review state
            <select formControlName="state">
              <option value="">All states</option>
              @for (state of states; track state) {
                <option [value]="state">{{ state | label }}</option>
              }
            </select>
          </label>
          <label class="field"
            >Record type
            <select formControlName="kind">
              <option value="">All types</option>
              <option value="payment">Payment</option>
              <option value="invoice">Invoice</option>
            </select>
          </label>
          <label class="field full"
            >Review allocation
            <select formControlName="allocated">
              <option value="">All allocation states</option>
              <option value="true">Allocated by review</option>
              <option value="false">No review allocation</option>
            </select>
          </label>
        </form>
        @if (queue$ | async; as data) {
          @switch (data.state) {
            @case ('loading') {
              <p class="inset" role="status">Loading exceptions…</p>
            }
            @case ('error') {
              <p class="inset danger" role="alert">{{ data.message }}</p>
            }
            @case ('ready') {
              <ul class="queue-list">
                @for (record of data.value.items; track record.id) {
                  <li>
                    <a
                      routerLink="."
                      [queryParams]="{ exception: record.id }"
                      [attr.aria-current]="(selected$ | async) === record.id ? 'true' : null"
                    >
                      <span class="queue-record">
                        <strong>{{ record.recordId || 'Missing identifier' }}</strong>
                        <span>{{ record.amountMinor | minor: record.currency }}</span>
                      </span>
                      <span class="queue-meta">
                        <span>Original outcome · {{ record.category | label }}</span>
                        <span>
                          <span class="sr-only">Review state </span>
                          <app-status [value]="record.reviewState" />
                        </span>
                      </span>
                      <span class="queue-meta">
                        {{ record.allocated ? 'Allocated by review' : 'No review allocation' }}
                      </span>
                    </a>
                  </li>
                } @empty {
                  <li class="empty">No exceptions match these filters.</li>
                }
              </ul>
              <app-pagination
                [page]="data.value.page"
                [size]="data.value.size"
                [total]="data.value.total"
                label="Exception pages"
                (pageChange)="page.next($event)"
              />
            }
          }
        }
      </section>
      <div class="case-workspace">
        @if (context.id | async; as runId) {
          @if (selected$ | async; as selected) {
            @for (record of [{ id: selected, run: runId }]; track record.run + record.id) {
              <app-exception-case
                [runId]="record.run"
                [exceptionId]="record.id"
                (reviewed)="refresh.next()"
              />
            }
          } @else {
            <section class="panel blank-panel">
              <h3>Select an exception</h3>
              <p>The workspace shows the source record, eligible invoices, and decision history.</p>
            </section>
          }
        }
      </div>
    </div>
  `,
})
export class Investigation {
  readonly context = inject(RunContext);
  private readonly api = inject(WorkspaceApi);
  private readonly route = inject(ActivatedRoute);
  readonly refresh = new BehaviorSubject<void>(undefined);
  readonly page = new BehaviorSubject(0);
  readonly states: ReviewState[] = ['OPEN', 'REVIEWED', 'DEFERRED', 'NEEDS_EVIDENCE'];

  readonly filters = new FormGroup({
    search: new FormControl('', { nonNullable: true }),
    category: new FormControl('', { nonNullable: true }),
    state: new FormControl<ReviewState | ''>('', { nonNullable: true }),
    kind: new FormControl<Kind | ''>('', { nonNullable: true }),
    allocated: new FormControl<ExceptionFilter['allocated']>('', { nonNullable: true }),
  });

  readonly selected$ = this.route.queryParamMap.pipe(
    map((params) => params.get('exception')),
    distinctUntilChanged(),
  );

  // Filter changes reset paging. switchMap suppresses responses from superseded requests.
  private readonly filter$ = this.filters.valueChanges.pipe(
    debounceTime(220),
    map(() => this.filters.getRawValue()),
    startWith(this.filters.getRawValue()),
    switchMap((filter: ExceptionFilter) => {
      this.page.next(0);
      return combineLatest([this.context.id, this.page, this.refresh]).pipe(
        switchMap(([id, page]) => load(this.api.exceptions(id, filter, page))),
      );
    }),
  );

  readonly queue$ = this.filter$;
}
