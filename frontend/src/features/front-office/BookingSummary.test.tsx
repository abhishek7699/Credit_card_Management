import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test, vi } from 'vitest';
import { BookingSummary } from './BookingSummary';
import { makeRoom } from './testFixtures';

test('breaks the price down into dates, nights, rate and the server total', () => {
  render(
    <BookingSummary room={makeRoom()} checkIn="2030-01-10" checkOut="2030-01-12" nights={2} onChangeRoom={vi.fn()} />,
  );
  const summary = screen.getByRole('complementary', { name: 'Booking summary' });
  expect(summary).toHaveTextContent('Room 101 · Standard');
  expect(summary).toHaveTextContent('Thu, 10 Jan 2030');
  expect(summary).toHaveTextContent('Sat, 12 Jan 2030');
  expect(summary).toHaveTextContent('2 nights');
  expect(summary).toHaveTextContent('$129.00 per night');
  expect(screen.getByTestId('summary-total')).toHaveTextContent('$258.00');
});

test('states what is true about payment and the card', () => {
  render(
    <BookingSummary room={makeRoom()} checkIn="2030-01-10" checkOut="2030-01-12" nights={2} onChangeRoom={vi.fn()} />,
  );
  expect(screen.getByText(/Nothing is charged now/)).toBeInTheDocument();
  expect(screen.getByText(/never store the number or security code/)).toBeInTheDocument();
});

test('works without a photo, and lets the guest pick another room', async () => {
  const onChangeRoom = vi.fn();
  render(
    <BookingSummary room={makeRoom({ photos: [] })} checkIn="2030-01-10" checkOut="2030-01-12" nights={2} onChangeRoom={onChangeRoom} />,
  );
  await userEvent.click(screen.getByRole('button', { name: 'Choose a different room' }));
  expect(onChangeRoom).toHaveBeenCalled();
});
