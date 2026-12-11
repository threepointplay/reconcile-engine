import { AsyncPipe } from '@angular/common';
import { Component, inject } from '@angular/core';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { BehaviorSubject, combineLatest, startWith, switchMap, tap } from 'rxjs';

import { JobStatus, load, WorkspaceApi } from '../shared/api';
import { jobStatuses, LabelPipe, Pagination } from '../shared/presentation';
import { RunList } from './run-list';

@Component({
  selector: 'app-history',
  imports: [AsyncPipe, LabelPipe, Pagination, ReactiveFormsModule, RouterLink, RunList],
  template: `
    <header class="page-header">
      <div>
        <h1>Run history</h1>
        <p>Browse imports and access persisted results.</p>
      </div>
      <a class="button primary" routerLink="/import">Import files</a>
    </header>
    <section class="panel" aria-label="Run history results">
      <div class="panel-header">
        <label class="inline-field"
          >Status
          <select [formControl]="status">
            <option value="">All statuses</option>
            @for (value of statuses; track value) {
              <option [value]="value">{{ value | label }}</option>
            }
          </select>
        </label>
        <button class="button compact" (click)="refresh.next()">Refresh</button>
      </div>
      @if (results$ | async; as data) {
        @switch (data.state) {
          @case ('loading') {
            <p class="inset" role="status">Loading runs…</p>
          }
          @case ('error') {
            <p class="inset danger" role="alert">{{ data.message }}</p>
          }
          @case ('ready') {
            <app-run-list [runs]="data.value.items" />
            <app-pagination
              [page]="data.value.page"
              [size]="data.value.size"
              [total]="data.value.total"
              (pageChange)="page.next($event)"
            />
          }
        }
      }
    </section>
  `,
})
export class History {
  private readonly api = inject(WorkspaceApi);
  readonly status = new FormControl<JobStatus | ''>('', { nonNullable: true });
  readonly statuses = jobStatuses;
  readonly page = new BehaviorSubject(0);
  readonly refresh = new BehaviorSubject<void>(undefined);

  readonly results$ = combineLatest([
    this.status.valueChanges.pipe(
      tap(() => this.page.next(0)),
      startWith('' as const),
    ),
    this.page,
    this.refresh,
  ]).pipe(switchMap(([status, page]) => load(this.api.runs(page, status))));
}
