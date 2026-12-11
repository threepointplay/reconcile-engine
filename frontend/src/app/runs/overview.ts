import { AsyncPipe, DatePipe } from '@angular/common';
import { Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { BehaviorSubject, forkJoin, map, of, switchMap } from 'rxjs';

import { load, WorkspaceApi } from '../shared/api';
import { ControlTable, ExceptionCounts } from './control-table';
import { RunList } from './run-list';

@Component({
  selector: 'app-overview',
  imports: [AsyncPipe, DatePipe, RouterLink, ControlTable, ExceptionCounts, RunList],
  template: `
    <header class="page-header">
      <div>
        <h1>Reconciliation overview</h1>
        <p>Monitor runs and review per-currency balances.</p>
      </div>
      <a class="button primary" routerLink="/import">Import files</a>
    </header>

    @if (data$ | async; as data) {
      @switch (data.state) {
        @case ('loading') {
          <p class="notice" role="status">Loading overview…</p>
        }
        @case ('error') {
          <div class="notice danger" role="alert">
            {{ data.message }}
            <button class="button compact" (click)="refresh.next()">Try again</button>
          </div>
        }
        @case ('ready') {
          @if (data.value.latest; as latest) {
            <div class="section-heading">
              <div>
                <h2>Latest completed run</h2>
                <p>{{ latest.run.createdAt | date: 'MMM d, yyyy · HH:mm' }}</p>
              </div>
              <a class="button" [routerLink]="['/runs', latest.run.id]">Open run</a>
            </div>
            <dl class="metric-grid">
              <div>
                <dt>Engine confirmed payments</dt>
                <dd>{{ latest.summary.metrics['confirmed_payments'] }}</dd>
              </div>
              <div>
                <dt>Engine unresolved payments</dt>
                <dd>{{ latest.summary.metrics['unresolved_payments'] }}</dd>
              </div>
              <div>
                <dt>Review allocations</dt>
                <dd>{{ latest.summary.financialResolutions }}</dd>
              </div>
            </dl>
          } @else {
            <section class="panel blank-panel">
              <h2>No completed runs</h2>
              <p>
                Import an invoice file and a payment file to calculate balances and identify exceptions.
              </p>
              <a class="button" routerLink="/import">Start an import</a>
            </section>
          }
          <div class="overview-grid" [class.no-breakdown]="!data.value.latest">
            <div class="overview-main">
              @if (data.value.latest; as latest) {
                <app-control-table [summary]="latest.summary" />
              }
              <section class="panel" aria-labelledby="recent-heading">
                <div class="panel-header">
                  <h2 id="recent-heading">Recent runs</h2>
                  <a routerLink="/runs">View history</a>
                </div>
                <app-run-list [runs]="data.value.recent.items" />
              </section>
            </div>
            @if (data.value.latest; as latest) {
              <app-exception-counts [summary]="latest.summary" />
            }
          </div>
        }
      }
    }
  `,
})
export class Overview {
  private readonly api = inject(WorkspaceApi);
  readonly refresh = new BehaviorSubject<void>(undefined);

  readonly data$ = this.refresh.pipe(
    switchMap(() =>
      load(
        forkJoin({
          recent: this.api.runs(0, '', 5),
          latest: this.api.runs(0, 'COMPLETED', 1).pipe(
            switchMap((result) => {
              const run = result.items[0];
              return run
                ? this.api.summary(run.id).pipe(map((summary) => ({ run, summary })))
                : of(null);
            }),
          ),
        }),
      ),
    ),
  );
}
