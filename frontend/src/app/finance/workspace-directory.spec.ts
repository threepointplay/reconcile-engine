import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { WorkspaceDirectory } from './workspace-directory';

describe('Opening the workspace directory', () => {
  const recent = '/api/v4/workspaces/recent?page=0';
  let http: HttpTestingController;

  beforeEach(() => {
    vi.useFakeTimers();
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    vi.useRealTimers();
    http.verify();
  });

  it('recovers from an early gateway error without refreshing', async () => {
    const fixture = TestBed.createComponent(WorkspaceDirectory);
    http.expectOne(recent).flush('', { status: 502, statusText: 'Bad Gateway' });
    await vi.advanceTimersByTimeAsync(500);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Getting Clerklet ready');
    http.expectOne(recent).flush({ items: [], total: 0, page: 0, size: 25 });
    await Promise.resolve();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Start reconciliation');
  });

  it('bounds the whole wait and lets the user retry a failed startup', async () => {
    const fixture = TestBed.createComponent(WorkspaceDirectory);
    http.expectOne(recent).flush('', { status: 503, statusText: 'Unavailable' });
    await vi.advanceTimersByTimeAsync(500);
    const stalled = http.expectOne(recent);
    await vi.advanceTimersByTimeAsync(89_500);
    expect(stalled.cancelled).toBe(true);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('startup logs');
    fixture.nativeElement.querySelector('button').click();
    http.expectOne(recent).flush({ items: [], total: 0, page: 0, size: 25 });
    await Promise.resolve();
    expect(fixture.componentInstance.error()).toBe('');
    expect(fixture.componentInstance.workspaces()?.total).toBe(0);
  });

  it('surfaces application errors immediately', async () => {
    const fixture = TestBed.createComponent(WorkspaceDirectory);
    http
      .expectOne(recent)
      .flush({ detail: 'Check the database.' }, { status: 500, statusText: 'Error' });
    await Promise.resolve();
    expect(fixture.componentInstance.error()).toBe('Check the database.');
  });
});
