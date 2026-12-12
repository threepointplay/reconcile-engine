import { test, expect } from '@playwright/test';

const invoice = {
  name: 'invoices.csv',
  mimeType: 'text/csv',
  buffer: Buffer.from(
    'invoice_id,customer_id,invoice_date,amount,currency\nINV-01,CUST-1,2026-04-01,25.00,CAD\n',
  ),
};

const payment = {
  name: 'payments.csv',
  mimeType: 'text/csv',
  buffer: Buffer.from(
    'payment_id,invoice_reference,payment_date,amount,currency,customer_id\n' +
      'PAY-01,,2026-04-02,25.00,CAD,CUST-1\n' +
      'PAY-02,,2026-04-03,25.00,CAD,CUST-1\n',
  ),
};

test('imports, investigates, handles a stale decision, settles, audits and downloads the original report', async ({
  page,
  request,
}) => {
  await page.goto('/import');
  await page.getByRole('button', { name: 'Start reconciliation' }).click();
  await expect(page.getByText('Choose a CSV file.', { exact: true })).toHaveCount(2);
  await page.getByLabel('Invoice file').setInputFiles(invoice);
  await page.getByLabel('Payment file').setInputFiles(payment);
  await page.getByRole('button', { name: 'Start reconciliation' }).click();

  await expect(page.getByRole('heading', { name: 'Financial controls' })).toBeVisible({
    timeout: 30_000,
  });
  const runPath = new URL(page.url()).pathname;
  const runId = runPath.split('/').at(-1);
  const original = await request.get(`/api/v1/runs/${runId}/artifacts/control_totals.csv`);
  expect(original.ok()).toBeTruthy();
  const originalControls = await original.body();

  await page
    .getByRole('navigation', { name: 'Run sections' })
    .getByRole('link', { name: 'Exceptions' })
    .click();
  const search = page.getByRole('searchbox', { name: 'Search record or reference' });
  await search.fill('PAY-01');
  await page.getByRole('link', { name: /PAY-01/ }).click();
  await expect(page.getByRole('rowheader', { name: /INV-01/ })).toBeVisible();
  const exceptionId = new URL(page.url()).searchParams.get('exception');
  const decisionUrl = `/api/v1/runs/${runId}/exceptions/${exceptionId}/decisions`;

  await page.getByLabel('Operator ID').fill('demo-operator');
  await page.getByRole('combobox', { name: 'Action', exact: true }).selectOption('DEFER');
  await page.getByLabel('Decision reason').fill('Confirmed the source documents.');
  const otherReview = await request.post(decisionUrl, {
    data: {
      requestId: crypto.randomUUID(),
      expectedVersion: 0,
      action: 'NOTE',
      actor: 'second-operator',
      reason: 'Initial evidence uploaded.',
    },
  });
  expect(otherReview.ok()).toBeTruthy();

  await page.getByRole('button', { name: 'Save decision' }).click();
  await expect(page.getByRole('alert')).toContainText('This exception changed.');
  await page.getByRole('button', { name: 'Refresh evidence' }).click();
  await expect(page.getByLabel('Decision reason')).toHaveValue('Confirmed the source documents.');

  await page.getByRole('combobox', { name: 'Action', exact: true }).selectOption('APPLY_EXACT_MATCH');
  await page
    .getByRole('combobox', { name: 'Candidate invoice' })
    .selectOption({ label: 'INV-01 · Line 2' });
  await page.getByRole('checkbox', { name: /Authorize full allocation/ }).check();
  await page.getByRole('button', { name: 'Save decision' }).click();
  await expect(page.getByText('Exact settlement committed.')).toBeVisible();
  await expect(
    page.getByRole('region', { name: 'PAY-01' }).getByText('Allocated by review'),
  ).toBeVisible();

  await search.fill('INV-01');
  await page.getByLabel('Record type').selectOption('invoice');
  await page.getByLabel('Original outcome').selectOption('unmatched_invoice');
  await page.getByRole('combobox', { name: 'Review state' }).selectOption('OPEN');
  const allocation = page.getByRole('combobox', { name: 'Review allocation' });
  await allocation.selectOption('false');
  await expect(page.getByText('No exceptions match these filters.')).toBeVisible();
  await allocation.selectOption('true');
  const invoiceItem = page.getByRole('link', { name: /INV-01/ });
  await expect(invoiceItem).toContainText('Original outcome · Unmatched invoice');
  await expect(invoiceItem).toContainText('Allocated by review');
  await expect(invoiceItem).toContainText('Open');
  await invoiceItem.click();
  const invoiceDetail = page.getByRole('region', { name: 'INV-01' });
  await expect(invoiceDetail.getByText('Original engine outcome')).toBeVisible();
  await expect(invoiceDetail.getByText('Unmatched invoice', { exact: true })).toBeVisible();
  await expect(invoiceDetail.getByText('Allocated by review')).toBeVisible();
  await expect(invoiceDetail.getByText('Open', { exact: true })).toBeVisible();
  await expect(invoiceDetail.getByText('Allocation ID')).toBeVisible();

  await page.getByRole('link', { name: 'Audit log' }).click();
  await expect(page.getByText('Apply exact settlement', { exact: true })).toBeVisible();
  await expect(page.getByText('Confirmed the source documents.')).toBeVisible();
  await expect(page.getByText('Initial evidence uploaded.')).toBeVisible();

  await page.getByRole('link', { name: 'Summary', exact: true }).click();
  const cadRow = page.getByRole('row', { name: /^CAD/ }).first();
  await expect(cadRow).toHaveText(/CAD\s*50\.00\s*0\.00\s*25\.00\s*25\.00\s*25\.00/);
  const download = page.waitForEvent('download');
  await page.getByRole('link', { name: 'report.html', exact: true }).click();
  expect((await download).suggestedFilename()).toBe('report.html');
  const after = await request.get(`/api/v1/runs/${runId}/artifacts/control_totals.csv`);
  expect(await after.body()).toEqual(originalControls);
});

test('distinguishes structural CSV validation from completed runs with exceptions', async ({ page }) => {
  await page.goto('/import');
  await page
    .getByLabel('Invoice file')
    .setInputFiles({ ...invoice, buffer: Buffer.from('wrong_header\n') });
  await page.getByLabel('Payment file').setInputFiles(payment);
  await page.getByRole('button', { name: 'Start reconciliation' }).click();

  await expect(page.getByRole('alert')).toContainText('CSV validation failed', { timeout: 30_000 });
  await expect(page.getByRole('alert')).toContainText('missing required columns');
  await expect(page.getByRole('link', { name: 'Exceptions' })).toHaveCount(0);

  const runPrefix = new URL(page.url()).pathname.split('/').at(-1)?.slice(0, 8);
  await page
    .getByRole('navigation', { name: 'Workspace' })
    .getByRole('link', { name: 'Run history' })
    .click();
  await page.getByRole('combobox', { name: 'Status' }).selectOption('FAILED');
  await expect(page.getByRole('columnheader', { name: 'Finished' })).toBeVisible({
    timeout: 15_000,
  });
  const recordedRun = page.getByRole('row').filter({ has: page.getByRole('link', { name: runPrefix }) });
  await expect(recordedRun).toContainText('Failed');
});
