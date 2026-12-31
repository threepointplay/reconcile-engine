import { APIRequestContext, expect, Page, test } from '@playwright/test';

async function fixture(request: APIRequestContext, invoices = '', payments = '') {
  const id = crypto.randomUUID();
  const base = '/api/v4/workspaces';
  const api = base + '/' + id;
  const url = '/workspaces/' + id;
  expect(
    (await request.post(base, { data: { requestId: id, name: 'Current work checks' } })).ok(),
  ).toBeTruthy();
  async function upload(kind: string, rows: string) {
    const header =
      kind === 'payment'
        ? 'payment_id,customer_id,payment_date,amount,currency,invoice_reference'
        : 'invoice_id,customer_id,invoice_date,amount,currency';
    const result = await request.post(api + '/imports', {
      headers: { 'Idempotency-Key': crypto.randomUUID() },
      multipart: {
        kind,
        namespace: 'books',
        file: {
          name: kind + '.csv',
          mimeType: 'text/csv',
          buffer: Buffer.from(header + '\n' + rows + '\n'),
        },
      },
    });
    expect(result.ok()).toBeTruthy();
    return (await result.json()).result;
  }
  if (invoices) expect((await upload('invoice', invoices)).valid).toBe(true);
  if (payments) expect((await upload('payment', payments)).valid).toBe(true);
  const current = async () => (await request.get(api + '/current-work')).json();
  return { api, url, current, upload };
}

const invoice = 'INV-41,Maple,2026-10-01,80.00,CAD';
const payment = 'PAY-41,Maple,2026-10-05,80.00,CAD,';
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const select = (page: Page, name: string) => page.getByRole('combobox', { name, exact: true });
async function run(page: Page, url: string) {
  await page.goto(url);
  await expect(page.locator('.matching')).toBeVisible();
  const options = page.getByText('Match payments again or change options');
  if (await options.isVisible()) await options.click();
  await button(page, 'Match payments').click();
  await expect(page.getByRole('heading', { name: 'Current work', exact: true })).toBeVisible();
}
async function manual(page: Page, amount: string) {
  await page.getByLabel('Amount').fill(amount);
  await button(page, 'Preview balances').click();
  await page.getByLabel('Operator ID').fill('Reviewer');
  await page.getByLabel('Allocation reason').fill('Checked bank advice');
  await button(page, 'Confirm allocation group').click();
}

test('empty workspace, manual partial and full, interrupted response, zero-case reversal', async ({
  page,
  request,
}) => {
  const { url, api, current, upload } = await fixture(request);
  await page.goto(url);
  await expect(page.getByRole('link', { name: 'Import invoices or payments' })).toBeVisible();
  await expect(button(page, 'Match payments')).toHaveCount(0);
  await upload('invoice', invoice);
  await upload('payment', payment);
  await run(page, url);
  await button(page, 'Review candidate').click();
  const report = api + '/runs/' + (await current()).latestRunId + '/report';
  const before = await (await request.get(report)).body();
  await page.getByText('Enter manual allocation').click();
  await expect(page.getByLabel('Amount')).toHaveValue('80.00');
  await expect(select(page, 'Invoice')).not.toHaveValue('');
  await expect(select(page, 'Payment')).not.toHaveValue('');
  await manual(page, '20');
  await expect(page.getByText('CAD 60.00 unapplied')).toBeVisible();
  await expect(page.getByRole('table', { name: 'Balances at commitment' })).toContainText('CAD 60.00');
  await button(page, 'Review candidate').click();
  await expect(button(page, 'Preview proposal 1')).toHaveCount(0);
  await page.getByText('Enter manual allocation').click();
  await expect(page.getByLabel('Amount')).toHaveValue('60.00');
  await page.route(
    '**/allocations',
    async (route) => {
      expect((await route.fetch()).ok()).toBeTruthy();
      await route.abort('failed');
    },
    { times: 1 },
  );
  await manual(page, '60');
  await expect(page.getByRole('alert')).toBeVisible();
  await button(page, 'Confirm allocation group').click();
  await expect(page.getByText(/No current payment or evidence issues/)).toBeVisible();
  await expect(page.getByText('CAD 0.00 unapplied')).toBeVisible();
  const ledger = await (await request.get(api + '/allocations')).json();
  expect(ledger.total).toBe(2);
  expect(ledger.items[0].sourceExceptionId).toBeTruthy();
  expect((await current()).reviews).toBe(0);
  await page.goto(url + '/payments?record=' + ledger.items[0].lines[0].paymentId);
  await expect(page.getByText('Open audit history')).toBeVisible();
  await expect(page.getByText('Allocate this record')).toHaveCount(0);
  await run(page, url);
  await expect(page.getByText(/No current payment or evidence issues/)).toBeVisible();
  await page.goto(url + '/audit');
  await page.locator('summary').first().click();
  await button(page, 'Reverse allocation').click();
  await page.getByLabel('Operator ID').fill('Reviewer');
  await page.getByLabel('Reversal reason').fill('Correction');
  await button(page, 'Confirm reversal').click();
  await expect(page.getByText(/Reversal committed/)).toBeVisible();
  await page.goto(url + '/exceptions');
  await expect(page.getByText('CAD 60.00 unapplied')).toBeVisible();
  await expect(button(page, 'Review candidate')).toBeVisible();
  expect(await (await request.get(report)).body()).toEqual(before);
});

test('subset confirmation leaves the remaining pair and reversal restores the group', async ({
  page,
  request,
}) => {
  const { url, api, current } = await fixture(
    request,
    'I40,A,2026-01-01,40,CAD\nI60,A,2026-01-01,60,CAD',
    'P40,A,2026-01-02,40,CAD,\nP60,A,2026-01-02,60,CAD,',
  );
  await run(page, url);
  await button(page, 'Ambiguous group').click();
  await page.getByText('Enter manual allocation').click();
  await expect(page.getByText('Related records')).toBeVisible();
  await expect(select(page, 'Payment')).toHaveValue('');
  await expect(select(page, 'Invoice')).toHaveValue('');
  await page.goto(url + '/exceptions');
  await button(page, 'Ambiguous group').click();
  await page.getByLabel('Operator ID').fill('Reviewer');
  await page.getByLabel('Review reason').fill('Only the 40 pair');
  await button(page, 'Preview proposal 1').click();
  await expect(page.getByRole('table', { name: 'Allocation balance preview' })).toContainText('P40');
  await button(page, 'Confirm proposal 1').click();
  await expect(page.getByText('CAD 60.00 outstanding')).toBeVisible();
  await expect(page.getByRole('row', { name: /Review candidate/ })).toContainText('P60, I60');
  const runId = (await current()).latestRunId;
  const decision = (await (await request.get(api + '/reviews')).json()).items[0];
  const reversed = await request.post(api + '/allocations/' + decision.settlementId + '/reverse', {
    data: { requestId: crypto.randomUUID(), actor: 'Reviewer', reason: 'Correction' },
  });
  expect(reversed.ok()).toBeTruthy();
  await page.reload();
  await expect(page.getByText('CAD 100.00 unapplied')).toBeVisible();
  await button(page, 'Ambiguous group').click();
  await expect(button(page, 'Preview proposal 1')).toHaveCount(0);
  await page.getByText('Search, filters and past matches').click();
  await select(page, 'View').selectOption(runId);
  await expect(page.getByRole('cell', { name: 'Confirmed', exact: true })).toBeVisible();
  await button(page, 'Ambiguous group').click();
  await expect(button(page, 'Preview proposal 1')).toHaveCount(0);
});

test('a competing edit invalidates both proposal and manual previews without losing evidence', async ({
  page,
  request,
}) => {
  const { url, api, current } = await fixture(request, invoice, payment);
  await run(page, url);
  await button(page, 'Review candidate').click();
  await page.getByLabel('Operator ID').fill('First operator');
  await page.getByLabel('Review reason').fill('Retain my evidence');
  await button(page, 'Preview proposal 1').click();
  await expect(button(page, 'Confirm proposal 1')).toBeVisible();
  async function change() {
    const snapshot = await current();
    const line = snapshot.conditions[0].proposals[0].lines[0];
    const lines = [{ ...line, amountMinor: '500' }];
    const preview = await (await request.post(api + '/allocations/preview', { data: lines })).json();
    const response = await request.post(api + '/allocations', {
      data: {
        lines,
        expectedRevision: preview.revision,
        requestId: crypto.randomUUID(),
        actor: 'Second operator',
        reason: 'Independent payment',
      },
    });
    expect(response.ok()).toBeTruthy();
  }
  await change();
  await button(page, 'Confirm proposal 1').click();
  await expect(page.getByRole('alert')).toContainText('preview again');
  await expect(button(page, 'Confirm proposal 1')).toHaveCount(0);
  await expect(page.getByText('CAD 75.00 outstanding')).toBeVisible();
  if (process.env['CLERKLET_SCREENSHOTS'])
    await page.screenshot({ path: process.env['CLERKLET_SCREENSHOTS'] + '/stale.png', fullPage: true });
  await expect(page.getByLabel('Review reason')).toHaveValue('Retain my evidence');
  await page.getByText('Enter manual allocation').click();
  await expect(page.getByLabel('Amount')).toHaveValue('75.00');
  await page.getByLabel('Amount').fill('20');
  await button(page, 'Preview balances').click();
  await expect(page.getByLabel('Operator ID')).toHaveValue('First operator');
  await change();
  await button(page, 'Confirm allocation group').click();
  await expect(page.getByRole('alert')).toContainText('preview again');
  await expect(button(page, 'Confirm allocation group')).toHaveCount(0);
  await expect(page.getByLabel('Amount')).toHaveValue('20');
  await expect(page.getByText(/PAY-41.*70.00 remaining/)).toBeVisible();
  await button(page, 'Preview balances').click();
  await expect(page.getByLabel('Allocation reason')).toHaveValue('Retain my evidence');
  await button(page, 'Confirm allocation group').click();
  await expect(page.getByText('CAD 50.00 unapplied')).toBeVisible();
  expect((await current()).reviews).toBe(0);
});

test('overpayment and rejected source remain visible, with positive lookup beyond page one', async ({
  page,
  request,
}) => {
  const rows = Array.from({ length: 51 }, (_, i) => 'N' + (10 + i) + ',Green,2026-01-01,10,CAD');
  const cash = rows
    .slice(0, 25)
    .map(
      (_, i) => 'P' + (10 + i) + ',Green,2026-01-02,' + (i === 0 ? '15' : '10') + ',CAD,N' + (10 + i),
    );
  const { url, current, upload } = await fixture(request, rows.join('\n'), cash.join('\n'));
  await run(page, url);
  await expect(button(page, 'Unapplied overpayment')).toBeVisible();
  await expect(page.getByText('CAD 5.00 unapplied')).toBeVisible();
  expect((await upload('invoice', rows[0].replace(',10,CAD', ',11,CAD'))).valid).toBe(false);
  await page.reload();
  await expect(button(page, 'Import conflict')).toBeVisible();
  await button(page, 'Unapplied overpayment').click();
  await page.getByText('Enter manual allocation').click();
  await expect(select(page, 'Payment')).not.toHaveValue('');
  await expect(select(page, 'Invoice')).toHaveValue('');
  await page.getByLabel('Find invoices').fill('Green');
  await button(page, 'Find invoices').click();
  await expect(page.getByText(/26 available invoices/)).toBeVisible();
  await page.getByRole('group', { name: 'Available invoices' }).getByText('Next').click();
  const option = select(page, 'Invoice');
  await option.selectOption({ label: 'N60 · green · 2026-01-01 · books · CAD 10.00' });
  await page.getByLabel('Find invoices').fill('N35');
  await button(page, 'Find invoices').click();
  await expect(page.getByText(/1 available invoice/)).toBeVisible();
  await expect(option.locator('option:checked')).toContainText('N60');
  await manual(page, '5.00');
  await expect(page.getByText('CAD 0.00 unapplied')).toBeVisible();
  await expect(button(page, 'Import conflict')).toBeVisible();
  expect((await current()).progress[0].control.outstanding).toBe('25500');
});
