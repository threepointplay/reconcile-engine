import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';

import { ExceptionDetail } from '../shared/api';
import { ExceptionCase } from './exception-case';

const PATH = '/api/v1/runs/test-run/exceptions/test-exception';
const detail: ExceptionDetail = {
  item: {
    id: 'test-exception',
    kind: 'payment',
    sourceRow: 2,
    recordId: 'PAY-1',
    category: 'review_candidate',
    explanation: 'One candidate meets the criteria.',
    currency: 'CAD',
    amountMinor: '1500',
    reviewState: 'OPEN',
    version: 0,
    allocated: false,
  },
  original: {
    invoice_reference: null,
    related_invoice_id: null,
    raw_amount: '15.00',
    raw_currency: 'CAD',
    validation_error: null,
    raw_record: { fields: { payment_id: 'PAY-1' }, extra_fields: [] },
  },
  candidates: [
    {
      invoiceSourceRow: 2,
      invoiceId: 'INV-1',
      currency: 'CAD',
      amountMinor: '1500',
      dateDistanceDays: 1,
      candidateCount: 1,
      available: true,
      invoice: {
        customer_id: 'C-1',
        invoice_date: '2026-01-01',
        status: 'unmatched',
        outstanding_minor: '1500',
      },
    },
  ],
  advisory: [],
  resolution: null,
};

describe('ExceptionCase', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [ExceptionCase],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
  });

  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('presents API evidence and refreshes a conflicted decision while retaining the operator and reason', async () => {
    const fixture = TestBed.createComponent(ExceptionCase);
    fixture.componentRef.setInput('runId', 'test-run');
    fixture.componentRef.setInput('exceptionId', 'test-exception');
    fixture.detectChanges();
    await fixture.whenStable();

    const http = TestBed.inject(HttpTestingController);
    http.expectOne(PATH).flush(detail);
    http
      .expectOne((request) => request.url === PATH + '/decisions')
      .flush({ items: [], page: 0, size: 10, total: 0 });
    fixture.detectChanges();

    const element = fixture.nativeElement as HTMLElement;
    expect(element.textContent).toContain('INV-1');
    expect(element.textContent).toContain('One candidate meets the criteria.');

    const component = fixture.componentInstance;
    component.form.patchValue({
      actor: 'test-reviewer',
      reason: 'Checked remittance.',
      action: 'CONFIRM_ASSOCIATION',
      invoice: 2,
    });
    component.submit(detail);
    const write = http.expectOne(PATH + '/decisions');
    expect(write.request.body).toMatchObject({ expectedVersion: 0, invoiceSourceRow: 2 });
    write.flush({ detail: 'This exception changed.' }, { status: 409, statusText: 'Conflict' });
    fixture.detectChanges();

    expect(element.querySelector('[role=alert]')?.textContent).toContain('This exception changed.');
    const refresh = Array.from(element.querySelectorAll('button')).find((button) =>
      button.textContent?.includes('Refresh evidence'),
    );
    refresh?.click();
    expect(component.form.controls.reason.value).toBe('Checked remittance.');
    expect(component.form.controls.action.value).toBe('');

    http.expectOne(PATH).flush({ ...detail, item: { ...detail.item, version: 1 } });
    http
      .expectOne((request) => request.url === PATH + '/decisions')
      .flush({ items: [], page: 0, size: 10, total: 0 });
    fixture.detectChanges();
    expect(element.textContent).toContain('Record version1');
  });
});
