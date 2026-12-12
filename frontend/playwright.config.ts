import { defineConfig, devices } from '@playwright/test';

export default defineConfig({
  testDir: './e2e',
  fullyParallel: true,
  retries: process.env['CI'] ? 1 : 0,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: {
    ...devices['Desktop Chrome'],
    baseURL: process.env['WORKSPACE_BASE_URL'] ?? 'http://127.0.0.1:4200',
    channel: process.env['PLAYWRIGHT_CHANNEL'],
    trace: 'retain-on-failure',
  },
});
