import { expect, test, type Page } from '@playwright/test';
import { readFileSync } from 'node:fs';

/**
 * Screenshots of the guest front office (hero, results, filters, room detail, booking, confirmation, and the
 * loading / empty / error states) on desktop, tablet and phone, for the README and the demo.
 *
 * Runs against `npm run dev` with the API mocked at the network layer from a real server response
 * (e2e/fixtures/availability.json), so it needs no docker-compose stack and produces the same pictures
 * every run. Files go to docs/screenshots/guest/ at the repo root.
 */

const OUT = new URL('../../docs/screenshots/guest/', import.meta.url);
const FIXTURE = JSON.parse(readFileSync(new URL('./fixtures/availability.json', import.meta.url), 'utf8'));

type Room = { roomType: string; roomNumber: string; view: string; maxGuests: number; nightlyRate: number };

/** Applies the same filters the server does, so the filtered pictures are real. */
async function mockApi(page: Page, options: { status?: number; error?: string; delayMs?: number; empty?: boolean } = {}) {
  await page.route('**/api/v1/public/availability*', async (route) => {
    if (options.delayMs) await new Promise((r) => setTimeout(r, options.delayMs));
    if (options.status) {
      return route.fulfill({ status: options.status, json: options.error ? { error: options.error } : {} });
    }
    const q = new URL(route.request().url()).searchParams;
    const rooms = (FIXTURE.rooms as Room[]).filter(
      (r) =>
        !options.empty &&
        (!q.get('roomType') || r.roomType === q.get('roomType')) &&
        (!q.get('view') || r.view === q.get('view')) &&
        (!q.get('guests') || r.maxGuests >= Number(q.get('guests'))) &&
        (!q.get('maxPrice') || r.nightlyRate <= Number(q.get('maxPrice'))),
    );
    return route.fulfill({ json: { ...FIXTURE, rooms, totalAvailable: options.empty ? 0 : FIXTURE.totalAvailable } });
  });
  // The server's estimate for room 204 over 3 nights (199.00 a night), copied from a real response.
  const estimate = {
    currency: 'USD',
    lines: [
      { costCode: 'ROOM', description: 'Room charge', amount: 597.0, tax: false },
      { costCode: 'SVC', description: 'Service fee', amount: 11.94, tax: false },
      { costCode: 'TAX_SALES', description: 'Sales tax', amount: 36.54, tax: true },
      { costCode: 'TAX_OCC', description: 'Occupancy tax', amount: 35.82, tax: true },
    ],
    subtotal: 608.94,
    totalTax: 72.36,
    estimatedTotal: 681.3,
  };
  await page.route('**/api/v1/public/estimate*', (route) =>
    route.fulfill({
      json: {
        roomId: 'c0bc82ec-33af-47e0-8128-c174b5ac362b', roomNumber: '204', roomType: 'DELUXE',
        checkIn: '2027-03-01', checkOut: '2027-03-04', nights: 3, estimate,
      },
    }),
  );
  await page.route('**/api/v1/public/bookings', (route) =>
    route.fulfill({
      status: 201,
      json: {
        bookingId: '7c1f0a52-3b8e-4c1d-9a55-2f0d6b1e8a90',
        status: 'CONFIRMED',
        roomNumber: '204',
        roomType: 'DELUXE',
        checkIn: '2027-03-01',
        checkOut: '2027-03-04',
        nights: 3,
        total: 597,
        payAtCheckout: true,
        estimate,
      },
    }),
  );
}

async function shot(page: Page, name: string, fullPage = false) {
  await page.waitForTimeout(400); // let transitions and lazy images settle
  await page.screenshot({ path: new URL(name, OUT).pathname, fullPage });
}

async function search(page: Page) {
  await page.getByLabel('Check-in').fill('2027-03-01');
  await page.getByLabel('Check-out').fill('2027-03-04');
  await page.getByRole('button', { name: 'Search rooms' }).click();
}

const DESKTOP = { width: 1280, height: 860 };
const TABLET = { width: 820, height: 1100 };
const PHONE = { width: 390, height: 844 };

test.describe('desktop', () => {
  test.use({ viewport: DESKTOP });

  test('hero and search', async ({ page }) => {
    await mockApi(page);
    await page.goto('/');
    await shot(page, '01-desktop-hero.png');
  });

  test('results with filters', async ({ page }) => {
    await mockApi(page);
    await page.goto('/');
    await search(page);
    await expect(page.getByTestId('offer-101')).toBeVisible();
    await shot(page, '02-desktop-results.png');
    await page.getByLabel('Room type').selectOption('DELUXE');
    await page.getByLabel('View').selectOption('SUNNY');
    await expect(page.getByTestId('offer-205')).toBeVisible();
    await expect(page.getByTestId('offer-101')).toHaveCount(0);
    await shot(page, '03-desktop-filtered.png');
  });

  test('room detail', async ({ page }) => {
    await mockApi(page);
    await page.goto('/');
    await search(page);
    await page.getByRole('button', { name: 'View details for room 205' }).click();
    await expect(page.getByRole('dialog')).toBeVisible();
    await shot(page, '04-desktop-room-detail.png');
  });

  test('booking summary and form', async ({ page }) => {
    await mockApi(page);
    await page.goto('/');
    await search(page);
    await page.getByRole('button', { name: 'Book room 204' }).click();
    await expect(page.getByRole('complementary', { name: 'Booking summary' })).toBeVisible();
    await shot(page, '05-desktop-booking.png');
  });

  test('confirmation', async ({ page }) => {
    await mockApi(page);
    await page.goto('/');
    await search(page);
    await page.getByRole('button', { name: 'Book room 204' }).click();
    await page.getByLabel('First name').fill('Jane');
    await page.getByLabel('Last name').fill('Candy-Smith');
    await page.getByLabel('Government ID (last 4 digits)').fill('1234');
    await page.getByLabel('Date of birth').fill('1990-05-17');
    await page.getByLabel('Phone').fill('+15555550123');
    await page.getByLabel('Card number').fill('5102589999999913');
    await page.getByLabel('Expiry (MM/YY)').fill('10/50');
    await page.getByLabel('CVV').fill('123');
    await page.getByLabel('Name on card').fill('Jane Candy-Smith');
    await page.getByRole('button', { name: 'Confirm booking' }).click();
    await expect(page.getByRole('heading', { name: 'Booking confirmed' })).toBeVisible();
    await shot(page, '06-desktop-confirmation.png');
  });

  test('states: loading, nothing free, nothing matches, error', async ({ page }) => {
    await mockApi(page, { delayMs: 1500 });
    await page.goto('/');
    await search(page);
    await expect(page.getByText('Checking availability…')).toBeVisible();
    await shot(page, '07-desktop-loading.png');
  });

  test('state: nothing free', async ({ page }) => {
    await mockApi(page, { empty: true });
    await page.goto('/');
    await search(page);
    await expect(page.getByText(/no rooms are free/i)).toBeVisible();
    await shot(page, '08-desktop-nothing-free.png');
  });

  test('state: server rule error', async ({ page }) => {
    await mockApi(page, { status: 400, error: 'a stay can be at most 14 nights (requested 29)' });
    await page.goto('/');
    await page.getByLabel('Check-in').fill('2027-03-01');
    await page.getByLabel('Check-out').fill('2027-03-30');
    await page.getByRole('button', { name: 'Search rooms' }).click();
    await expect(page.getByRole('alert')).toContainText('at most 14 nights');
    await shot(page, '09-desktop-error.png');
  });
});

test.describe('tablet', () => {
  test.use({ viewport: TABLET });

  test('results', async ({ page }) => {
    await mockApi(page);
    await page.goto('/');
    await search(page);
    await expect(page.getByTestId('offer-101')).toBeVisible();
    await shot(page, '10-tablet-results.png');
  });
});

test.describe('phone', () => {
  test.use({ viewport: PHONE });

  test('hero, results, detail and booking', async ({ page }) => {
    await mockApi(page);
    await page.goto('/');
    await shot(page, '11-phone-hero.png');
    await search(page);
    await expect(page.getByTestId('offer-101')).toBeVisible();
    await page.getByTestId('offer-101').scrollIntoViewIfNeeded();
    await shot(page, '12-phone-results.png');
    await page.getByRole('button', { name: 'View details for room 101' }).click();
    await shot(page, '13-phone-room-detail.png');
    await page.getByRole('button', { name: 'Book this room' }).click();
    await expect(page.getByRole('complementary', { name: 'Booking summary' })).toBeVisible();
    await shot(page, '14-phone-booking.png');
  });
});
