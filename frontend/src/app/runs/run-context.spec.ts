import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { RunContext } from './run-context';

describe('RunContext', () => {
  afterEach(() => {
    TestBed.inject(HttpTestingController).verify();
    vi.useRealTimers();
  });

  it('polls a queued run until completion and shares the poll between tabs', async () => {
    vi.useFakeTimers();
    TestBed.configureTestingModule({
      providers: [RunContext, provideHttpClient(), provideHttpClientTesting()],
    });

    const context = TestBed.inject(RunContext);
    const http = TestBed.inject(HttpTestingController);
    const seen: string[] = [];
    const first = context.detail$.subscribe((data) => {
      if (data.state === 'ready') {
        seen.push(data.value.run.status);
      }
    });
    const second = context.detail$.subscribe();
    context.id.next('test-run');

    await vi.advanceTimersByTimeAsync(0);
    http.expectOne('/api/v1/runs/test-run').flush({ run: { id: 'test-run', status: 'QUEUED' } });
    await vi.advanceTimersByTimeAsync(1200);
    http.expectOne('/api/v1/runs/test-run').flush({ run: { id: 'test-run', status: 'COMPLETED' } });
    await vi.advanceTimersByTimeAsync(2400);

    expect(seen).toEqual(['QUEUED', 'COMPLETED']);
    http.expectNone('/api/v1/runs/test-run');
    first.unsubscribe();
    second.unsubscribe();
  });
});
