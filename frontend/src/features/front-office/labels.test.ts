import { expect, test } from 'vitest';
import { amenityLabel, bathroomLabel, formatStayDate, guestsLabel, roomTypeLabel, viewLabel } from './labels';

test('turns server codes into words', () => {
  expect(roomTypeLabel('DELUXE')).toBe('Deluxe');
  expect(viewLabel('SUNNY')).toBe('Sunny side');
  expect(bathroomLabel('PRIVATE_BATHTUB')).toBe('Private bathroom with bathtub');
  expect(amenityLabel('AIR_CONDITIONING')).toBe('Air conditioning');
});

test('falls back to a readable form for a code it does not know', () => {
  expect(roomTypeLabel('FAMILY_LOFT')).toBe('Family loft');
  expect(viewLabel('POOL')).toBe('Pool');
  expect(bathroomLabel('OUTDOOR')).toBe('Outdoor');
  expect(amenityLabel('SAFE')).toBe('Safe');
});

test('guests label uses the singular for one', () => {
  expect(guestsLabel(1)).toBe('Sleeps 1');
  expect(guestsLabel(4)).toBe('Sleeps 4');
});

test('formats a stay date as the same calendar day, whatever the timezone', () => {
  expect(formatStayDate('2030-01-10')).toBe('Thu, 10 Jan 2030');
});
