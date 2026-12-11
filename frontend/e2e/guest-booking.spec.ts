import { expect, test } from '@playwright/test';

/**
 * Guest front office against a live stack with card validation OFF (the default
 * docker-compose.yml, no card-validation overlay): search -> Book room -> form -> confirmation.
 * Uses Mastercard's sandbox test card; with validation off the card is accepted without a call out.
 */
const isoDate = (d: Date) => d.toISOString().slice(0, 10);

test('guest searches, opens the booking form for room 101 and sees the confirmation', async ({ page }) => {
  // Dec 1 to Dec 5 of the next December that is still ahead of today (and within the 365-day window).
  const now = new Date();
  const year = now.getUTCMonth() === 11 && now.getUTCDate() > 1 ? now.getUTCFullYear() + 1 : now.getUTCFullYear();
  // Room 101 stays booked for those nights after a run, so a rerun on the same stack can start elsewhere:
  // E2E_CHECK_IN=2027-05-03 npm run e2e
  const start = process.env['E2E_CHECK_IN'] ? new Date(`${process.env['E2E_CHECK_IN']}T00:00:00Z`) : new Date(Date.UTC(year, 11, 1));
  const checkIn = isoDate(start);
  const checkOut = isoDate(new Date(start.getTime() + 4 * 86_400_000));

  await page.goto('/');
  await page.getByLabel('Check-in').fill(checkIn);
  await page.getByLabel('Check-out').fill(checkOut);
  await page.getByRole('button', { name: 'Search rooms' }).click();

  await page.getByRole('button', { name: 'Book room 101' }).click();
  const form = page.getByRole('form', { name: 'Your details for room 101' });
  await expect(form).toBeVisible();
  await expect(form.getByLabel('Card number')).toBeVisible();

  await form.getByLabel('First name').fill('Jane');
  await form.getByLabel('Last name').fill('Candy-Smith');
  await form.getByLabel('Government ID (last 4 digits)').fill('1234');
  await form.getByLabel('Date of birth').fill('1990-05-17');
  await form.getByLabel('Phone').fill('+15555550123');
  await form.getByLabel('Card number').fill('5102589999999913');
  await form.getByLabel('Expiry (MM/YY)').fill('10/50');
  await form.getByLabel('CVV').fill('123');
  await form.getByLabel('Name on card').fill('Jane Candy-Smith');
  await form.getByRole('button', { name: 'Confirm booking' }).click();

  await expect(page).toHaveURL(/\/booked\//, { timeout: 15_000 });
  await expect(page.getByRole('heading', { name: 'Booking confirmed' })).toBeVisible();
});

test('a failed search shows the server message and no stale rooms', async ({ page }) => {
  const now = new Date();
  const start = new Date(now.getTime() + 30 * 86_400_000);
  const ok = new Date(start.getTime() + 2 * 86_400_000);
  const tooLong = new Date(start.getTime() + 20 * 86_400_000);

  await page.goto('/');
  await page.getByLabel('Check-in').fill(isoDate(start));
  await page.getByLabel('Check-out').fill(isoDate(ok));
  await page.getByRole('button', { name: 'Search rooms' }).click();
  await expect(page.getByRole('button', { name: 'Book room 101' })).toBeVisible();

  await page.getByLabel('Check-out').fill(isoDate(tooLong));
  await page.getByRole('button', { name: 'Search rooms' }).click();
  await expect(page.getByRole('alert')).toContainText('at most 14 nights');
  await expect(page.getByRole('button', { name: 'Book room 101' })).toHaveCount(0);
});
