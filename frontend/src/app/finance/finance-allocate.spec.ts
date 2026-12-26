import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { describe, expect, it, vi } from 'vitest';

import { decimalToMinor, FinanceAllocate } from './finance-allocate';
import { FinanceApi } from './finance-api';

describe('manual allocation amounts', () => {
  it('converts decimal text in exact minor units, including the supported maximum', () => {
    expect(decimalToMinor('21.3')).toBe('2130');
    expect(decimalToMinor('0.07')).toBe('7');
    expect(decimalToMinor('92233720368547758.07')).toBe('9223372036854775807');
  });

  it('rejects unrepresentable amounts and non-decimal input', () => {
    for (const amount of ['92233720368547758.08', '1e4', '0', '-2.00', '1.001', '', 'Infinity']) {
      expect(decimalToMinor(amount)).toBeNull();
    }
  });
});

describe('FinanceAllocate', () => {
  it('requires a fresh server preview after the proposed amount changes', async () => {
    const preview = vi.fn().mockResolvedValue({ revision: 3, balances: [] });
    const allocate = vi.fn();
    const route = {
      snapshot: { queryParamMap: convertToParamMap({}) },
      parent: { snapshot: { paramMap: convertToParamMap({ workspaceId: 'workspace' }) } },
    };
    TestBed.configureTestingModule({
      imports: [FinanceAllocate],
      providers: [
        provideRouter([]),
        { provide: ActivatedRoute, useValue: route },
        {
          provide: FinanceApi,
          useValue: { records: vi.fn().mockResolvedValue({ items: [] }), preview, allocate },
        },
      ],
    });
    const fixture = TestBed.createComponent(FinanceAllocate);
    const component = fixture.componentInstance;
    component.lines.set([{ id: 1, payment: 'p1', invoice: 'i1', amount: '1.25' }]);
    component.actor = 'reviewer';
    component.reason = 'Checked the remittance';
    await component.preview();
    fixture.detectChanges();
    expect(preview).toHaveBeenCalledWith('workspace', [
      { paymentId: 'p1', invoiceId: 'i1', amountMinor: '125' },
    ]);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Confirm allocation group');

    const amount = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      'input[inputmode="decimal"]',
    );
    expect(amount).not.toBeNull();
    await fixture.whenStable();
    if (!amount) throw new Error('Expected the allocation amount input');
    amount.value = '1.75';
    amount.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(component.review()).toBeNull();
    expect((fixture.nativeElement as HTMLElement).textContent).not.toContain('Confirm allocation group');
    await component.commit();
    expect(allocate).not.toHaveBeenCalled();
  });
});
