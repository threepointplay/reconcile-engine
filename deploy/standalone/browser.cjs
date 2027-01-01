// The extracted app is already running in an isolated profile. Use no custom Origin header here.
const { chromium, expect } = require('../../frontend/node_modules/@playwright/test');
const { writeFileSync } = require('node:fs');

(async () => {
  const origin = process.env.WORKSPACE_BASE_URL;
  const browser = await chromium.launch({ channel: 'msedge' });
  try {
    const page = await browser.newPage();
    const problems = [];
    page.on('pageerror', (error) => problems.push(error.message));
    page.on('console', (message) => {
      if (message.type() === 'error') problems.push(message.text());
    });
    page.on('request', (request) => {
      if (!request.url().startsWith(origin + '/')) problems.push('Unexpected destination');
    });
    const started = Date.now();
    await page.goto(origin + '/#clerklet=' + process.env.CLERKLET_TEST_SESSION);
    await expect(page.locator('.welcome')).toBeVisible();
    console.log('Directory visible in ' + (Date.now() - started) + ' ms after navigation');
    await expect(page.locator('.mast')).toHaveCSS('background-color', 'rgb(255, 255, 255)');
    await page.getByRole('button', { name: 'Menu' }).press('Enter');
    await page.getByRole('button', { name: 'Settings' }).click();
    await expect(page.getByRole('button', { name: 'Set up Ask Clerklet' })).toBeVisible();
    await expect(page.getByText('Help Clerklet grow')).toHaveCount(0);
    await page.keyboard.press('Escape');
    await page.getByRole('button', { name: 'Open sample workspace' }).click();
    await expect(page.getByRole('heading', { name: 'Sample workspace' })).toBeVisible();
    await page.getByRole('link', { name: 'History' }).click();
    await page.reload();
    await expect(page.getByRole('heading', { name: 'Sample workspace' })).toBeVisible();
    expect(problems).toEqual([]);
    const response = await page.request.get(origin + '/api/v4/workspaces/1683c444-f29a-4610-9387-f245b82fee04/export');
    expect(response.ok()).toBeTruthy();
    writeFileSync(process.argv[2], await response.body());
    console.log('PASS styled startup, settings, sample and history reload');
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
