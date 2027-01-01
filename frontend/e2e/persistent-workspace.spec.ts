import { expect, Page, test } from '@playwright/test';

const invoice =
  'Ref,Customer,Issued,Value,Code\nI-1,C,2026-04-01,25.00,CAD\nI-2,C,2026-04-01,25.00,CAD\n';
const payment = 'payment_id,payment_date,amount,currency,customer_id\nP-1,2026-04-02,25.00,CAD,C\n';

function sections(page: Page) {
  return page.getByRole('navigation', { name: 'Workspace sections' });
}

async function chooseCsv(page: Page, name: string, data: string) {
  await page
    .getByLabel(name === 'invoices.csv' ? 'Invoice file' : 'Payment file')
    .setInputFiles({ name, mimeType: 'text/csv', buffer: Buffer.from(data) });
}

test('imports mapped CSVs, reviews competing proposals, reverses, and exports', async ({
  page,
  request,
}) => {
  await page.goto('/');
  await page.locator('.welcome').waitFor();
  if (await page.getByRole('button', { name: 'New workspace' }).isVisible())
    await page.getByRole('button', { name: 'New workspace' }).click();
  await page.getByLabel('Workspace name').fill(`Browser reconciliation ${crypto.randomUUID()}`);
  await page.getByRole('button', { name: /Create workspace|Start reconciliation/ }).click();
  await sections(page).getByRole('link', { name: 'Import', exact: true }).click();
  await chooseCsv(page, 'invoices.csv', invoice);
  await page.getByLabel('Invoice number').selectOption('Ref');
  await page.getByLabel('Date', { exact: true }).selectOption('Issued');
  await page.getByLabel('Customer', { exact: true }).selectOption('Customer');
  await page.getByLabel('Amount', { exact: true }).selectOption('Value');
  await page.getByRole('combobox', { name: 'Currency', exact: true }).selectOption('Code');

  await expect(page.getByText('2 records · 2 new · 0 duplicates')).toBeVisible();
  await page.getByRole('button', { name: 'Import invoices', exact: true }).click();
  await expect(page.getByText('2 records imported. 0 duplicates skipped.')).toBeVisible();

  await chooseCsv(page, 'payments.csv', payment);
  await page.getByRole('button', { name: 'Import payments', exact: true }).click();
  await expect(page.getByText('1 record imported. 0 duplicates skipped.')).toBeVisible();

  await sections(page).getByRole('link', { name: 'Overview', exact: true }).click();
  await page.getByRole('button', { name: 'Match payments' }).click();
  await page.getByRole('button', { name: 'Multiple possible matches', exact: true }).click();
  const runUrl = new URL(page.url());
  const reportUrl = `/api/v4/workspaces/${runUrl.pathname.split('/')[2]}/runs/${runUrl.searchParams.get('run')}/report`;
  const original = await request.get(reportUrl);
  expect(original.ok()).toBeTruthy();
  const originalReport = await original.body();
  expect(originalReport.toString()).toContain('AMBIGUOUS_GROUP');
  await page.getByLabel('Reviewed by').fill('browser reviewer');
  await page.getByLabel('Review reason').fill('The remittance specifies the other invoice.');
  await page.getByRole('button', { name: 'Not the right match · 1' }).click();
  await expect(page.getByText('Review decision recorded.')).toBeVisible();
  await page.getByLabel('Review reason').fill('Verified the remittance against the invoice.');
  await page.getByRole('button', { name: 'Review match 2' }).click();
  await expect(page.getByRole('table', { name: 'Allocation balance preview' })).toBeVisible();
  await page.getByRole('button', { name: 'Confirm match 2' }).click();
  await expect(page.getByText('Allocation saved', { exact: true })).toBeVisible();
  await expect(page.getByText(/CAD 25.00 applied from P-1 to I-2/)).toBeVisible();

  await sections(page).getByRole('link', { name: 'History', exact: true }).click();
  await page.getByRole('button', { name: 'Decisions' }).click();
  await expect(
    page.getByText('Verified the remittance against the invoice.', { exact: true }).last(),
  ).toBeVisible();
  await page.getByRole('button', { name: 'Allocations', exact: true }).click();
  await page.getByText(/Confirm · .* · browser reviewer · 1 line/).click();
  await expect(
    page.getByText('Verified the remittance against the invoice.', { exact: true }),
  ).toBeVisible();
  await expect(page.getByRole('link', { name: 'P-1', exact: true })).toBeVisible();
  await expect(page.getByRole('row', { name: /P-1/ })).toContainText('CAD 25.00');
  await page.getByRole('button', { name: 'Reverse allocation' }).click();
  await page.getByLabel('Reviewed by').fill('browser reviewer');
  await page.getByLabel('Reversal reason').fill('Correcting the selected invoice.');
  await page.getByRole('button', { name: 'Confirm reversal' }).click();
  await expect(page.getByText(/Reversal committed/)).toBeVisible();
  const after = await request.get(reportUrl);
  expect(after.ok()).toBeTruthy();
  expect(await after.body()).toEqual(originalReport);
  await sections(page).getByRole('link', { name: 'Overview', exact: true }).click();
  const totals = page.getByRole('region', { name: 'CAD balances' });
  await expect(totals).toContainText(
    /Payments received\s*CAD 25.00\s*Allocated\s*CAD 0.00\s*Unapplied\s*CAD 25.00\s*Outstanding invoices\s*CAD 50.00\s*of CAD 50.00/,
  );
  await expect(page.getByRole('alert')).toHaveCount(0);
  await page.getByRole('link', { name: /Export/ }).click();
  await page.getByText('Technical downloads').click();
  const download = page.waitForEvent('download');
  await page.getByRole('link', { name: 'Export workspace' }).click();
  expect((await download).suggestedFilename()).toMatch(/^reconciliation-.*\.jsonl$/);

  await sections(page).getByRole('link', { name: 'Review' }).click();
  await page.getByText('Manual allocation', { exact: true }).click();
  await page.getByRole('button', { name: 'Add line' }).click();
  for (const [index, source, amount] of [
    [1, 'I-1', '10.00'],
    [2, 'I-2', '5.00'],
  ] as const) {
    const line = page.getByRole('group', { name: `Line ${index}`, exact: true });
    const payment = line.getByRole('combobox', { name: 'Payment', exact: true });
    const invoice = line.getByRole('combobox', { name: 'Invoice', exact: true });
    await payment.selectOption({ label: 'P-1 · c · 2026-04-02 · books · CAD 25.00' });
    await invoice.selectOption({ label: `${source} · c · 2026-04-01 · books · CAD 25.00` });
    await line.getByLabel('Amount').fill(amount);
  }
  await page.getByRole('button', { name: 'Preview balances' }).click();
  await expect(page.getByRole('row', { name: /P-1/ })).toContainText('CAD 10.00');
  await page.getByLabel('Reviewed by').fill('browser reviewer');
  await page.getByLabel('Allocation reason').fill('Verified the split on the remittance.');
  await page.getByRole('button', { name: 'Confirm allocation group' }).click();
  await expect(page.getByText(/Allocation committed/)).toBeVisible();
});

test('opens the seeded offline sample and exposes cross-batch results and audit history', async ({
  page,
}) => {
  await page.goto('/');
  await page.getByRole('button', { name: 'Open sample workspace' }).click();
  await expect(page.getByRole('heading', { name: 'Sample workspace' })).toBeVisible();
  await expect(page.getByRole('region', { name: 'USD balances' })).toContainText(
    /Payments received\s*USD 55.00\s*Allocated\s*USD 55.00\s*Unapplied\s*USD 0.00\s*Outstanding invoices\s*USD 0.00\s*of USD 55.00/,
  );
  await expect(page.getByRole('alert')).toHaveCount(0);
  await sections(page).getByRole('link', { name: 'History' }).click();
  await page.getByRole('button', { name: 'Imports' }).click();
  await expect(page.getByRole('row', { name: /demo-invoices-repeat/ })).toContainText(
    /0\s*12\s*Accepted/,
  );
  await sections(page).getByRole('link', { name: 'History', exact: true }).click();
  await page.getByRole('button', { name: 'Allocations', exact: true }).click();
  await expect(page.getByText(/Manual · .* · demo-operator · 3 lines/)).toBeVisible();
  await expect(page.getByText(/Reverse · .* · demo-operator · 1 line/)).toBeVisible();
  await sections(page).getByRole('link', { name: 'Review', exact: true }).click();
  await page.getByRole('button', { name: 'Multiple possible matches', exact: true }).click();
  await expect(page.getByRole('region', { name: 'Proposal 2', exact: true })).toBeVisible();
  if (process.env['E2E_ADVISORY_MODE'] === 'mock') {
    await page.getByText('Need a second pair of eyes? Ask Clerklet').click();
    await page.getByRole('button', { name: 'Ask Clerklet', exact: true }).click();
    await expect(page.getByText('Simulated advisory', { exact: true })).toBeVisible();
    await expect(page.getByText(/No match recommended/)).toBeVisible();
  }
});
