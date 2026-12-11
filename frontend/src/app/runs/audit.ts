import { AsyncPipe, DatePipe } from '@angular/common';
import { Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { BehaviorSubject, combineLatest, switchMap } from 'rxjs';

import { load, WorkspaceApi } from '../shared/api';
import { LabelPipe, MinorPipe, Pagination, reviewActions } from '../shared/presentation';
import { RunContext } from './run-context';

@Component({
  selector: 'app-audit',
  imports: [AsyncPipe, DatePipe, LabelPipe, MinorPipe, Pagination, RouterLink],
  template: `
    <section class="panel">
      <header class="panel-header">
        <div>
          <h2>Audit log</h2>
          <p>Processing events and operator decisions, newest first.</p>
        </div>
        <button type="button" class="button compact" (click)="refresh.next()">Refresh events</button>
      </header>
      @if (events$ | async; as data) {
        @switch (data.state) {
          @case ('loading') {
            <p class="inset" role="status">Loading audit events…</p>
          }
          @case ('error') {
            <p class="inset danger" role="alert">{{ data.message }}</p>
          }
          @case ('ready') {
            <ol class="timeline">
              @for (event of data.value.items; track event.id) {
                <li>
                  <div class="timeline-title">
                    <strong>{{
                      event.details.action ? actions[event.details.action] : (event.type | label)
                    }}</strong>
                    <time [attr.datetime]="event.occurredAt">{{
                      event.occurredAt | date: 'MMM d, yyyy · HH:mm:ss'
                    }}</time>
                  </div>
                  <p>
                    {{ event.actor }}
                    @if (event.details.attempt; as attempt) {
                      <span> · Attempt {{ attempt }}</span>
                    }
                    @if (event.details.code; as code) {
                      <span> · {{ code | label }}</span>
                    }
                    @if (event.details.resultingState; as state) {
                      <span> · {{ event.details.previousState | label }} → {{ state | label }}</span>
                    }
                  </p>
                  @if (event.details.reason; as reason) {
                    <p class="event-reason">{{ reason }}</p>
                  }
                  @if (event.exceptionId; as id) {
                    <a [routerLink]="['../exceptions']" [queryParams]="{ exception: id }"
                      >Exception {{ id.slice(0, 8) }}</a
                    >
                  }
                  @if (event.details.jobId; as jobId) {
                    <p class="hint mono">Job {{ jobId }}</p>
                  }
                  @if (event.resolutionId; as resolution) {
                    <p class="hint">
                      Allocation {{ resolution }} ·
                      {{ event.details.amountMinor ?? null | minor: event.details.currency }}
                    </p>
                  }
                </li>
              } @empty {
                <li class="empty">No audit events yet.</li>
              }
            </ol>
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
export class Audit {
  private readonly context = inject(RunContext);
  private readonly api = inject(WorkspaceApi);
  readonly actions = reviewActions;
  readonly page = new BehaviorSubject(0);
  readonly refresh = new BehaviorSubject<void>(undefined);

  readonly events$ = combineLatest([this.context.id, this.page, this.refresh]).pipe(
    switchMap(([id, page]) => load(this.api.audit(id, page))),
  );
}
