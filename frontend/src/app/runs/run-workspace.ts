import { AsyncPipe, DatePipe } from '@angular/common';
import { Component, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { distinctUntilChanged, map } from 'rxjs';

import { Status } from '../shared/presentation';
import { RunContext } from './run-context';

@Component({
  selector: 'app-run-workspace',
  imports: [AsyncPipe, DatePipe, RouterLink, RouterLinkActive, RouterOutlet, Status],
  providers: [RunContext],
  template: `
    <a class="back-link" routerLink="/runs">← Run history</a>
    @if (context.detail$ | async; as state) {
      @switch (state.state) {
        @case ('loading') {
          <p class="notice" role="status">Loading run…</p>
        }
        @case ('error') {
          <div class="notice danger" role="alert">
            {{ state.message }}
            <button class="button compact" (click)="context.refresh.next()">Try again</button>
          </div>
        }
        @case ('ready') {
          <header class="page-header run-header">
            <div>
              <div class="run-title">
                <h1>
                  Run <span class="mono">{{ state.value.run.id.slice(0, 8) }}</span>
                </h1>
                <app-status [value]="state.value.run.status" />
              </div>
              <p>Imported {{ state.value.run.createdAt | date: 'MMM d, yyyy · HH:mm' }}</p>
            </div>
            <button class="button" type="button" (click)="context.refresh.next()">Refresh run</button>
          </header>
          <nav class="tabs" aria-label="Run sections">
            <a
              routerLink="."
              routerLinkActive="active"
              [routerLinkActiveOptions]="{ exact: true }"
              ariaCurrentWhenActive="page"
              >Summary</a
            >
            @if (state.value.run.status === 'COMPLETED') {
              <a routerLink="exceptions" routerLinkActive="active" ariaCurrentWhenActive="page">
                Exceptions <span class="tab-count">{{ state.value.exceptionCount }}</span>
              </a>
            }
            <a routerLink="audit" routerLinkActive="active" ariaCurrentWhenActive="page">Audit log</a>
          </nav>
          <router-outlet />
        }
      }
    }
  `,
})
export class RunWorkspace {
  readonly context = inject(RunContext);

  constructor() {
    inject(ActivatedRoute)
      .paramMap.pipe(
        map((params) => params.get('runId') ?? ''),
        distinctUntilChanged(),
        takeUntilDestroyed(),
      )
      .subscribe(this.context.id);
  }
}
