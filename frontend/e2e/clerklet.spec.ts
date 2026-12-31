import { expect, Page, test } from '@playwright/test';
import { readFile } from 'node:fs/promises';

test.use({ viewport: { width: 1366, height: 768 } });
const file = (name: string, contents: string) => ({
  name: name + '.csv',
  mimeType: 'text/csv',
  buffer: Buffer.from(contents + '\n'),
});
const paymentHeader = 'payment_id,customer_id,payment_date,amount,currency,invoice_reference\n';
const invoiceHeader = 'invoice_id,customer_id,invoice_date,amount,currency\n';
const mapped = file('invoices', 'Ref,Client,Date,Total,Unit\nINV-41,Maple,2026-10-01,80.00,CAD');
const payment = file('payments', paymentHeader + 'PAY-41,Maple,2026-10-05,80.00,CAD,');
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const tab = (page: Page, name: string) =>
  page.getByRole('navigation', { name: 'Workspace sections' }).getByRole('link', { name });
async function shot(page: Page, name: string) {
  if (!process.env['CLERKLET_SCREENSHOTS']) return;
  await page.screenshot({
    path: process.env['CLERKLET_SCREENSHOTS'] + '/' + name + '.png',
    fullPage: true,
    animations: 'disabled',
  });
}
async function start(page: Page, name: string) {
  await page.goto('/');
  await page.getByLabel('Workspace name').waitFor();
  if (name === 'Harbour Design' && (await button(page, 'Start reconciliation').isVisible()))
    await shot(page, 'launch');
  if (name === 'Birch Studio' && (await page.getByText('Harbour Design', { exact: true }).count()) === 1)
    await shot(page, 'returning');
  await page.getByLabel('Workspace name').fill(name);
  await page.getByRole('button', { name: /Start reconciliation|Create workspace/ }).click();
  await expect(page.getByLabel('Invoice file')).toBeAttached();
  return new URL(page.url()).pathname.split('/')[2];
}

test('mapped paired files through manual posting and immediate receipt', async ({ page, request }) => {
  const id = await start(page, 'Harbour Design');
  const base = '/api/v4/workspaces/' + id;
  await shot(page, 'import');
  await page.getByLabel('Invoice file').setInputFiles(mapped);
  await page.getByLabel('Payment file').setInputFiles(payment);
  const invoice = page.getByRole('region', { name: 'invoice import' });
  for (const [name, value] of Object.entries({
    'Invoice number': 'Ref',
    Customer: 'Client',
    Date: 'Date',
    Amount: 'Total',
    Currency: 'Unit',
  })) {
    await invoice.getByRole('combobox', { name, exact: true }).selectOption(value);
  }
  await expect(invoice.getByText('80.00', { exact: true })).toBeVisible();
  await expect(button(page, 'Import both files')).toBeEnabled();
  await shot(page, 'mapping');
  await button(page, 'Import both files').click();
  await expect(page.getByText('1 record imported. 0 duplicates skipped.')).toHaveCount(2);
  await expect(button(page, 'Match payments')).toBeVisible();
  await shot(page, 'imported');
  await button(page, 'Match payments').click();
  await expect(page.getByText(/Apply CAD 80.00 from maple to invoice INV-41/)).toBeVisible();
  await shot(page, 'review');
  await page.getByText('Enter manual allocation').click();
  await expect(page.getByLabel('Amount')).toHaveValue('80.00');
  await shot(page, 'manual');
  await button(page, 'Preview balances').click();
  await page.getByLabel('Operator ID').fill('Jo');
  await page.getByLabel('Allocation reason').fill('Confirmed by Maple');
  await shot(page, 'preview');
  const current = async () => (await request.get(base + '/current-work')).json();
  expect((await current()).progress[0].control.allocated).toBe('0');
  await button(page, 'Confirm allocation group').click();
  await expect(page.getByText('All tidy!')).toBeVisible();
  await expect(page.getByRole('table', { name: 'Balances at commitment' })).toContainText('CAD 0.00');
  await expect(page.getByText(/CAD 80.00 applied from PAY-41 to INV-41/)).toBeVisible();
  await shot(page, 'saved');
  expect((await current()).counts.total).toBe(0);
  await page.getByRole('link', { name: 'Export results' }).click();
  await shot(page, 'export');
  const download = page.waitForEvent('download');
  await page.getByRole('link', { name: /Financial summary/ }).click();
  const report = await download;
  expect(report.suggestedFilename()).toMatch(/^Clerklet-Harbour-Design-summary-\d{4}-\d{2}-\d{2}\.csv$/);
  expect(await readFile(await report.path(), 'utf8')).toContain(
    '"CAD","80.00","0.00","80.00","80.00","0.00"',
  );
  await tab(page, 'Overview').click();
  await expect(page.getByText('All tidy!')).toBeVisible();
  await shot(page, 'complete');
  await page.getByRole('link', { name: /^Allocated/ }).click();
  await page.getByRole('link', { name: 'PAY-41' }).click();
  await expect(page.getByText('Open audit history')).toBeVisible();
  await shot(page, 'balances');
  await tab(page, 'History').click();
  await page.locator('summary').first().click();
  await button(page, 'Reverse allocation').click();
  await expect(page.getByRole('table', { name: 'Allocation balance preview' })).toContainText(
    'CAD 80.00',
  );
  await shot(page, 'reversal');
  await page.getByLabel('Reversal reason').fill('Check again');
  await button(page, 'Confirm reversal').click();
  await expect(page.getByText(/Reversal committed/)).toBeVisible();
  await shot(page, 'history');
  await tab(page, 'Import').click();
  await page.getByLabel('Invoice file').setInputFiles(mapped);
  await expect(page.getByText(/0 new · 1 duplicate/)).toBeVisible();
  await shot(page, 'duplicate');
});

test('independent results, conflicting evidence, review only, keyboard and sample isolation', async ({
  page,
  request,
}) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  const id = await start(page, 'Birch Studio');
  const base = '/api/v4/workspaces/' + id;
  await tab(page, 'Overview').click();
  await expect(page.getByText(/Let’s get your books/)).toBeVisible();
  await shot(page, 'empty');
  const link = page.getByRole('link', { name: 'Import invoices or payments' });
  await link.focus();
  await page.keyboard.press('Enter');
  await page
    .getByLabel('Invoice file')
    .setInputFiles(file('sales', invoiceHeader + 'I1,Cedar,2026-10-01,100,CAD'));
  await page
    .getByLabel('Payment file')
    .setInputFiles(file('invalid', paymentHeader + 'P1,Cedar,2026-10-05,90.999,CAD,I1'));
  await expect(page.getByRole('alert')).toContainText('positive amount');
  await button(page, 'Import invoices').click();
  await expect(page.getByText(/1 record imported/)).toBeVisible();
  await expect(page.getByText('invalid.csv')).toBeVisible();
  await shot(page, 'invalid');
  const data = await page.evaluateHandle((contents) => {
    const drop = new DataTransfer();
    drop.items.add(new File([contents], 'bank.csv', { type: 'text/csv' }));
    return drop;
  }, paymentHeader + 'P1,Cedar,2026-10-05,90,CAD,I1\n');
  await page.locator('.drop').last().dispatchEvent('drop', { dataTransfer: data });
  await button(page, 'Import payments').click();
  await page.getByRole('checkbox').uncheck();
  await expect(page.getByText(/Review only. No money/)).toBeVisible();
  await button(page, 'Match payments').click();
  await expect(page.getByText(/Review only. No payments applied/)).toBeVisible();
  await expect(page.getByText('CAD 90.00 unapplied')).toBeVisible();
  await shot(page, 'review-only');
  await tab(page, 'Import').click();
  await page
    .getByLabel('Invoice file')
    .setInputFiles(file('changed', invoiceHeader + 'I1,Cedar,2026-10-01,101,CAD'));
  await page.getByText('Keep a copy of this rejected file').click();
  await button(page, 'Record rejected batch').click();
  await expect(page.getByText(/Rejected batch recorded/)).toBeVisible();
  await shot(page, 'conflict');
  await tab(page, 'Review').click();
  await expect(button(page, 'Import conflict')).toBeVisible();
  const before = await (await request.get(base + '/export')).body();
  await page.getByRole('link', { name: 'Workspaces', exact: true }).click();
  await expect(page.locator('a[href="/workspaces/' + id + '"]')).toBeVisible();
  await button(page, 'Open sample workspace').click();
  await expect(page.getByText(/Sample data/)).toBeVisible();
  await expect(page.getByRole('region', { name: 'USD balances' })).toBeVisible();
  await shot(page, 'sample');
  await page.setViewportSize({ width: 683, height: 768 });
  await expect(page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).resolves.toBe(
    true,
  );
  await shot(page, 'narrow');
  await tab(page, 'Review').click();
  await button(page, 'Ambiguous group').click();
  await expect(page.getByRole('region', { name: 'Proposal 2' })).toBeVisible();
  await expect(page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).resolves.toBe(
    true,
  );
  await page.setViewportSize({ width: 1366, height: 768 });
  await shot(page, 'alternatives');
  expect(await (await request.get(base + '/export')).body()).toEqual(before);
  await page.getByRole('link', { name: 'Workspaces', exact: true }).click();
  await page.locator('a[href="/workspaces/' + id + '"]').click();
  await expect(page.getByRole('heading', { name: 'Birch Studio' })).toBeVisible();
  await expect(page.getByText(/1 blocked/)).toBeVisible();
  await shot(page, 'overview');
});
test('multiple payments and invoices, automatic receipts and spreadsheet protection', async ({
  page,
  request,
}) => {
  const id = await start(page, 'Oak Interiors');
  const base = '/api/v4/workspaces/' + id;
  const invoices = [
    'B1,Oak,2026-10-01,60,CAD',
    'C1,Oak,2026-10-01,30,CAD',
    'C2,Oak,2026-10-01,40,CAD',
    'U1,Oak,2026-10-01,35,USD',
  ];
  const payments = [
    'P2,Oak,2026-10-03,25,CAD,',
    'P3,Oak,2026-10-03,35,CAD,',
    'P4,Oak,2026-10-03,50,CAD,',
    'P5,Oak,2026-10-03,20,CAD,',
    'U2,Oak,2026-10-03,35,USD,U1',
  ];
  await page
    .getByLabel('Invoice file')
    .setInputFiles(file('sales', invoiceHeader + invoices.join('\n')));
  await page.getByLabel('Payment file').setInputFiles(file('bank', paymentHeader + payments.join('\n')));
  await button(page, 'Import both files').click();
  await button(page, 'Match payments').click();
  await expect(page.getByText(/Applied automatically on/)).toContainText('USD 35.00');
  await shot(page, 'automatic');
  await page.getByText('Manual allocation', { exact: true }).click();
  async function group(lines: string[][], reason: string) {
    for (const [i, [p, inv, amount]] of lines.entries()) {
      if (i) await button(page, 'Add line').click();
      const row = page.getByRole('group', { name: 'Line ' + (i + 1), exact: true });
      for (const [label, ref] of [
        ['Payment', p],
        ['Invoice', inv],
      ]) {
        const select = row.getByRole('combobox', { name: label, exact: true });
        const option = select.locator('option').filter({ hasText: ref + ' ·' });
        await select.selectOption({ value: (await option.getAttribute('value')) ?? '' });
      }
      await row.getByLabel('Amount').fill(amount);
    }
    await button(page, 'Preview balances').click();
    await page.getByLabel('Operator ID').fill('@Oak');
    await page.getByLabel('Allocation reason').fill(reason);
    if (lines.length === 3) await shot(page, 'split');
    await button(page, 'Confirm allocation group').click();
    await expect(page.getByText(/Allocation committed/)).toBeVisible();
  }
  await group(
    [
      ['P2', 'B1', '25'],
      ['P3', 'B1', '35'],
    ],
    '=1+1',
  );
  await group(
    [
      ['P4', 'C1', '30'],
      ['P4', 'C2', '20'],
      ['P5', 'C2', '20'],
    ],
    '  +2, "quoted"\nsecond line',
  );
  const work = await (await request.get(base + '/current-work')).json();
  expect(work.progress.map((r: { control: { allocated: string } }) => r.control.allocated)).toEqual([
    '13000',
    '3500',
  ]);
  expect(work.counts.total).toBe(0);
  const csv = await (await request.get(base + '/reports/allocations.csv')).text();
  expect(csv).toContain("'@Oak");
  expect(csv).toContain("'=1+1");
  expect(csv).toContain(`'+2, ""quoted""\nsecond line`);
  await tab(page, 'Overview').click();
  await expect(page.getByText('All tidy!')).toBeVisible();
  await page
    .getByRole('region', { name: 'USD balances' })
    .getByRole('link', { name: /^Allocated/ })
    .click();
  await expect(page.getByRole('link', { name: 'U2' })).toBeVisible();
  await expect(page.getByRole('link', { name: 'P2' })).toHaveCount(0);
});
test('return to a draft without restoring confirmation, page and search long balances', async ({
  page,
  request,
}) => {
  const id = await start(page, 'North Pier');
  const base = '/api/v4/workspaces/' + id;
  const rows = Array.from({ length: 26 }, (_, i) => 'N' + (10 + i) + ',Green,2026-01-01,25,CAD');
  rows.push('Z' + '9'.repeat(240) + ',' + 'A'.repeat(320) + ',2026-01-01,10,CAD');
  await page.getByLabel('Invoice file').setInputFiles(file('sales', invoiceHeader + rows.join('\n')));
  await page
    .getByLabel('Payment file')
    .setInputFiles(file('bank', paymentHeader + 'P32,Green,2026-01-02,25,CAD,N32'));
  await button(page, 'Import both files').click();
  await page.getByRole('checkbox').uncheck();
  await button(page, 'Match payments').click();
  await page.getByText('Enter manual allocation').click();
  await page.getByLabel('Amount').fill('14.25');
  await button(page, 'Preview balances').click();
  await page.getByLabel('Operator ID').fill('Lee');
  await page.getByLabel('Allocation reason').fill('Checked deposit');
  await tab(page, 'Balances').click();
  await button(page, 'Next').click();
  await expect(page.getByRole('link', { name: 'N35' })).toBeVisible();
  await page.setViewportSize({ width: 1024, height: 700 });
  await page.evaluate(() => (document.documentElement.style.zoom = '2'));
  await expect(page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).resolves.toBe(
    true,
  );
  await page.evaluate(() => (document.documentElement.style.zoom = '1'));
  await page.getByRole('searchbox').fill('N32');
  await button(page, 'Apply filters').click();
  await expect(page.getByRole('link', { name: 'N32' })).toBeVisible();
  await tab(page, 'Review').click();
  await page.getByText('Enter manual allocation').click();
  await expect(page.getByText(/We kept your draft/)).toBeVisible();
  await expect(page.getByLabel('Amount')).toHaveValue('14.25');
  await expect(button(page, 'Confirm allocation group')).toHaveCount(0);
  await button(page, 'Preview balances').click();
  await expect(page.getByLabel('Allocation reason')).toHaveValue('Checked deposit');
  await button(page, 'Confirm allocation group').click();
  await expect(page.getByText('CAD 10.75 unapplied')).toBeVisible();
  await shot(page, 'partial');
  await tab(page, 'Overview').click();
  await expect(page.getByRole('link', { name: 'Review current work' })).toBeVisible();
  const s = await (await request.get(base + '/current-work')).json();
  expect(s.newRecordsSinceRun).toBe(false);
  expect(s.latestAutoReferences).toBe(false);
  await page.getByRole('button', { name: 'Help' }).click();
  await page.getByRole('link', { name: 'Earlier runs (V3)' }).click();
  await expect(page.getByRole('link', { name: 'V3 import' })).toBeVisible();
});
