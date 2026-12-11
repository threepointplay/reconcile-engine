import { inject, Injectable } from '@angular/core';
import {
  BehaviorSubject,
  combineLatest,
  EMPTY,
  exhaustMap,
  filter,
  ReplaySubject,
  shareReplay,
  switchMap,
  takeWhile,
  timer,
} from 'rxjs';

import { load, WorkspaceApi } from '../shared/api';

/** Shares one polling subscription across a run's nested routes. Completed jobs stop polling. */
@Injectable()
export class RunContext {
  private readonly api = inject(WorkspaceApi);
  readonly id = new ReplaySubject<string>(1);
  readonly refresh = new BehaviorSubject<void>(undefined);

  readonly detail$ = combineLatest([this.id, this.refresh]).pipe(
    switchMap(([id]) =>
      load(
        timer(0, 1200).pipe(
          exhaustMap(() => this.api.run(id)),
          // Pass the first terminal response through so every tab sees the final status.
          takeWhile((result) => ['QUEUED', 'RUNNING'].includes(result.run.status), true),
        ),
      ),
    ),
    shareReplay({ bufferSize: 1, refCount: true }),
  );

  readonly summary$ = this.detail$.pipe(
    filter((result) => result.state !== 'loading'),
    switchMap((result) =>
      result.state === 'ready' && result.value.run.status === 'COMPLETED'
        ? load(this.api.summary(result.value.run.id))
        : EMPTY,
    ),
    shareReplay({ bufferSize: 1, refCount: true }),
  );
}
