import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test, vi } from 'vitest';
import { BookingSummary } from './BookingSummary';
import { makeEstimate, makeRoom } from './testFixtures';

test('breaks the price down into dates, nights, rate and the server estimate', () => {
  render(
    <BookingSummary room={makeRoom()} checkIn="2030-01-10" checkOut="2030-01-12" nights={2}
      estimate={makeEstimate()} onChangeRoom={vi.fn()} />,
  );
  const summary = screen.getByRole('complementary', { name: 'Booking summary' });
  expect(summary).toHaveTextContent('Room 101 · Standard');
  expect(summary).toHaveTextContent('Thu, 10 Jan 2030');
  expect(summary).toHaveTextContent('Sat, 12 Jan 2030');
  expect(summary).toHaveTextContent('2 nights');
  expect(summary).toHaveTextContent('$129.00 per night');
  expect(screen.getByTestId('estimate-total')).toHaveTextContent('$294.43');
});

test('shows every estimate line with its cost code, description and amount, then the estimated total and the extras note', () => {
  render(
    <BookingSummary room={makeRoom()} checkIn="2030-01-10" checkOut="2030-01-12" nights={2}
      estimate={makeEstimate()} onChangeRoom={vi.fn()} />,
  );
  expect(screen.getByTestId('estimate-line-ROOM')).toHaveTextContent('ROOM Room charge$258.00');
  expect(screen.getByTestId('estimate-line-SVC')).toHaveTextContent('SVC Service fee$5.16');
  expect(screen.getByTestId('estimate-line-TAX_SALES')).toHaveTextContent('TAX_SALES Sales tax$15.79');
  expect(screen.getByTestId('estimate-line-TAX_OCC')).toHaveTextContent('TAX_OCC Occupancy tax$15.48');
  expect(screen.getByText('Estimated total')).toBeInTheDocument();
  expect(screen.getByText(/extras such as room service or the minibar are added at checkout/i)).toBeInTheDocument();
});

test('says the estimate is being worked out, and shows the error if it fails', () => {
  const { rerender } = render(
    <BookingSummary room={makeRoom()} checkIn="2030-01-10" checkOut="2030-01-12" nights={2} estimateLoading
      onChangeRoom={vi.fn()} />,
  );
  expect(screen.getByRole('status')).toHaveTextContent('Working out your estimate');
  expect(screen.queryByTestId('estimate-total')).not.toBeInTheDocument();

  rerender(
    <BookingSummary room={makeRoom()} checkIn="2030-01-10" checkOut="2030-01-12" nights={2}
      estimateError="Could not work out the estimate" onChangeRoom={vi.fn()} />,
  );
  expect(screen.getByRole('alert')).toHaveTextContent('Could not work out the estimate');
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
