import { defineConfig } from '@playwright/test';

/**
 * Two kinds of spec:
 *  - "mocked": every API call is intercepted in the spec (guest-/staff-screenshots). Needs only the
 *    frontend, so CI runs these on every pull request.
 *  - "live": talks to the real docker-compose stack through the dev server's /api proxy
 *    (guest-booking, staff-room-board). Run by hand: see README.md's Frontend section.
 *
 *   npx playwright test --project=mocked     # no Docker needed
 *   npx playwright test --project=live       # needs the stack (docker compose up)
 *
 * By default Playwright starts its own Vite dev server on a port nothing else uses, and fails if that
 * port is taken, so a leftover dev server (from another checkout or branch) can never be tested by
 * mistake. Set PLAYWRIGHT_BASE_URL to test a server you started yourself.
 */
const PORT = 5199;
const externalBaseUrl = process.env['PLAYWRIGHT_BASE_URL'];

export default defineConfig({
  testDir: './e2e',
  // Generous: the live flow has real async waits (the board's own 10s poll cycle) -- 30s wasn't enough.
  timeout: 90_000,
  retries: 0,
  reporter: process.env['CI'] ? [['line'], ['html', { open: 'never' }]] : [['list'], ['html', { open: 'never' }]],
  use: {
    baseURL: externalBaseUrl ?? `http://localhost:${PORT}`,
  },
  projects: [
    { name: 'mocked', testMatch: /-screenshots\.spec\.ts$/ },
    { name: 'live', testMatch: /(guest-booking|staff-room-board)\.spec\.ts$/ },
  ],
  ...(externalBaseUrl
    ? {}
    : {
        webServer: {
          command: `npx vite --port ${PORT} --strictPort`,
          url: `http://localhost:${PORT}`,
          reuseExistingServer: false,
          timeout: 60_000,
        },
      }),
});
