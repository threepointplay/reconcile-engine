import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { ImportRun } from './import-run';

describe('ImportRun', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [ImportRun],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });
  });

  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('identifies missing or unsupported files before sending an import', () => {
    const fixture = TestBed.createComponent(ImportRun);
    fixture.componentInstance.form.controls.invoices.setValue(new File(['a,b'], 'invoices.json'));

    fixture.componentInstance.submit();
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Choose a nonempty CSV file');
    expect(fixture.nativeElement.textContent).toContain('Choose a CSV file.');
    TestBed.inject(HttpTestingController).expectNone('/api/v1/runs');
  });

  it('retries an unchanged import with the same submission key', () => {
    const fixture = TestBed.createComponent(ImportRun);
    const router = TestBed.inject(Router);
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    const http = TestBed.inject(HttpTestingController);
    fixture.componentInstance.form.controls.invoices.setValue(new File(['a,b'], 'invoices.csv'));
    fixture.componentInstance.form.controls.payments.setValue(new File(['a,b'], 'payments.csv'));

    fixture.componentInstance.submit();
    const first = http.expectOne('/api/v1/runs');
    const key = first.request.headers.get('Idempotency-Key');
    expect(key).toBeTruthy();
    expect(first.request.body.get('reviewWindowDays')).toBe('7');
    first.flush({ detail: 'Temporarily unavailable.' }, { status: 503, statusText: 'Unavailable' });
    expect(fixture.componentInstance.failure()).toBe('Temporarily unavailable.');

    fixture.componentInstance.submit();
    const second = http.expectOne('/api/v1/runs');
    expect(second.request.headers.get('Idempotency-Key')).toBe(key);
    second.flush({ id: 'local-run' });

    expect(navigate).toHaveBeenCalledWith(['/runs', 'local-run']);
  });
});
