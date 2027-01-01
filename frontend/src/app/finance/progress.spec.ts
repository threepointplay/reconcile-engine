import { describe, expect, it } from 'vitest';
import { Control, CurrentWork } from './finance-api';
import { nextTask, percent } from './persistent-workspace';

const settled: Control = {
  currency: 'CAD',
  paymentTotal: '90071992547409933',
  allocated: '90071992547409933',
  unapplied: '0',
  invoiceTotal: '90071992547409933',
  outstanding: '0',
  valid: true,
};
function book(control: Control): CurrentWork {
  const counts = { total: 0, actionable: 0, blocked: 0, unassessed: 0, categories: {} };
  return {
    reviewComplete: control.unapplied === '0' && control.paymentTotal !== '0',
    paymentContexts: {},
    newRecordsSinceRun: true,
    latestAutoReferences: null,
    latestAutomaticAmounts: [],
    version: 1,
    revision: 3,
    asOf: '',
    imports: 2,
    reviews: 0,
    latestRunId: 'run',
    endingRevision: 2,
    runCoverage: 'STALE',
    windowDays: 30,
    assessment: 'ASSESSED',
    counts,
    conditions: [],
    progress: [{ control, payments: {}, invoices: {}, counts }],
  };
}

describe('Financial guidance', () => {
  it('never rounds an outstanding cent to 100 percent', () => {
    expect(percent({ ...settled, allocated: '90071992547409932', unapplied: '1' })).toBe(99.9);
    expect(percent({ ...settled, paymentTotal: '0', allocated: '0' })).toBeNull();
    expect(percent({ ...settled, valid: false })).toBeNull();
  });
  it('requires verified balances, complete assessment and no remaining work', () => {
    const s = book(settled);
    expect(nextTask(s)).toBe('clear');
    expect(nextTask({ ...s, assessment: 'LIMITED' })).toBe('review');
    expect(nextTask({ ...s, counts: { ...s.counts, total: 1, blocked: 1 } })).toBe('review');
    expect(nextTask(book({ ...settled, valid: false }))).toBe('check');
    expect(nextTask(book({ ...settled, outstanding: '1' }))).toBe('owed');
  });
  it('separates acknowledged work from amounts and outstanding invoices', () => {
    const cad = {
      ...settled,
      paymentTotal: '25500',
      allocated: '24000',
      unapplied: '1500',
      invoiceTotal: '28000',
      outstanding: '4000',
    };
    const s = { ...book(cad), reviewComplete: true };
    expect(percent(cad)).toBe(94.1);
    expect(nextTask(s)).toBe('reviewed');
    expect(nextTask({ ...s, assessment: 'LIMITED' })).toBe('review');
    expect(nextTask({ ...s, reviewComplete: false })).toBe('match');
    expect(nextTask({ ...s, reviewComplete: false, newRecordsSinceRun: false })).toBe('review');
  });
  it('guides only compatible open currencies to matching', () => {
    const invoices = book({
      ...settled,
      paymentTotal: '0',
      allocated: '0',
      outstanding: settled.invoiceTotal,
    });
    expect(nextTask(invoices)).toBe('payment');
    const cash = book({
      ...settled,
      currency: 'USD',
      invoiceTotal: '0',
      allocated: '0',
      unapplied: settled.paymentTotal,
    });
    expect(nextTask(cash)).toBe('invoice');
    invoices.progress.push(...cash.progress);
    expect(nextTask(invoices)).toBe('review');
    expect(
      nextTask({
        ...book({ ...settled, allocated: '1', outstanding: '1', unapplied: '1' }),
        newRecordsSinceRun: false,
      }),
    ).toBe('review');
    expect(
      nextTask(
        book({
          ...settled,
          allocated: '0',
          outstanding: settled.invoiceTotal,
          unapplied: settled.paymentTotal,
        }),
      ),
    ).toBe('match');
  });
});
