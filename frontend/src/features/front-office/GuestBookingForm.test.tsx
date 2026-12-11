import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test, vi } from 'vitest';
import { GuestBookingForm } from './GuestBookingForm';
import { makeRoom } from './testFixtures';
import type { OfferRoom } from './types';

const room: OfferRoom = makeRoom({ roomId: 'r1', roomNumber: '201', roomType: 'DELUXE', nightlyRate: 179, total: 358 });

async function fillCard(overrides: Partial<Record<'number' | 'expiry' | 'cvv' | 'name', string>> = {}) {
  await userEvent.type(screen.getByLabelText('Card number'), overrides.number ?? '5102 5899 9999 9913');
  await userEvent.type(screen.getByLabelText('Expiry (MM/YY)'), overrides.expiry ?? '10/50');
  await userEvent.type(screen.getByLabelText('CVV'), overrides.cvv ?? '123');
  await userEvent.type(screen.getByLabelText('Name on card'), overrides.name ?? 'Jane Candy-Smith');
}

test('blocks submit and shows field errors when required details are missing', async () => {
  const onSubmit = vi.fn();
  render(<GuestBookingForm room={room} onSubmit={onSubmit} submitting={false} serverError={null} />);

  await userEvent.click(screen.getByRole('button', { name: 'Confirm booking' }));

  expect(screen.getByText('Enter a phone number')).toBeInTheDocument();
  expect(screen.getByText('Card number is required')).toBeInTheDocument();
  expect(screen.getByText('Expiry date is required')).toBeInTheDocument();
  expect(screen.getByText('CVV is required')).toBeInTheDocument();
  expect(screen.getByText('Cardholder name is required')).toBeInTheDocument();
  expect(onSubmit).not.toHaveBeenCalled();
});

test('blocks submit on a malformed card, without sending anything', async () => {
  const onSubmit = vi.fn();
  render(<GuestBookingForm room={room} onSubmit={onSubmit} submitting={false} serverError={null} />);

  await userEvent.type(screen.getByLabelText('First name'), 'Jane');
  await userEvent.type(screen.getByLabelText('Phone'), '555');
  await fillCard({ number: '1234', expiry: '1050', cvv: '12' });
  await userEvent.click(screen.getByRole('button', { name: 'Confirm booking' }));

  expect(screen.getByText('Enter a valid card number (13–19 digits)')).toBeInTheDocument();
  expect(screen.getByText('Use MM/YY format')).toBeInTheDocument();
  expect(screen.getByText('CVV must be 3 or 4 digits')).toBeInTheDocument();
  expect(onSubmit).not.toHaveBeenCalled();
});

test('tells the guest nothing is charged and the card is never stored', () => {
  render(<GuestBookingForm room={room} onSubmit={vi.fn()} submitting={false} serverError={null} />);

  expect(screen.getByText(/nothing is charged, and we never store your card number or security code/i))
    .toBeInTheDocument();
});

test('rejects a malformed email and a zero adult count', async () => {
  const onSubmit = vi.fn();
  render(<GuestBookingForm room={room} onSubmit={onSubmit} submitting={false} serverError={null} />);

  await userEvent.type(screen.getByLabelText('First name'), 'Jane');
  await userEvent.type(screen.getByLabelText('Phone'), '555');
  await fillCard();
  await userEvent.type(screen.getByLabelText('Email (optional)'), 'not-an-email');
  await userEvent.clear(screen.getByLabelText('Adults'));
  await userEvent.type(screen.getByLabelText('Adults'), '0');
  await userEvent.click(screen.getByRole('button', { name: 'Confirm booking' }));

  expect(screen.getByText('Enter a valid email address')).toBeInTheDocument();
  expect(screen.getByText('At least one adult')).toBeInTheDocument();
  expect(onSubmit).not.toHaveBeenCalled();
});

test('submits trimmed details, with a blank email sent as null', async () => {
  const onSubmit = vi.fn();
  render(<GuestBookingForm room={room} onSubmit={onSubmit} submitting={false} serverError={null} />);

  await userEvent.type(screen.getByLabelText('First name'), '  Jane ');
  await userEvent.type(screen.getByLabelText('Last name'), ' Candy-Smith  ');
  await userEvent.type(screen.getByLabelText('Government ID (last 4 digits)'), 'ab12');
  fireEvent.change(screen.getByLabelText('Date of birth'), { target: { value: '1990-05-17' } });
  await userEvent.type(screen.getByLabelText('Phone'), ' +1 555 0100 ');
  await userEvent.clear(screen.getByLabelText('Children'));
  await userEvent.type(screen.getByLabelText('Children'), '2');
  await fillCard({ name: '  Jane Candy-Smith  ' });
  await userEvent.click(screen.getByRole('button', { name: 'Confirm booking' }));

  expect(onSubmit).toHaveBeenCalledWith({
    firstName: 'Jane',
    lastName: 'Candy-Smith',
    govIdLast4: 'ab12',
    dateOfBirth: '1990-05-17',
    guestPhone: '+1 555 0100',
    guestEmail: null,
    adults: 1,
    children: 2,
    // spaces are stripped from the number; the other card fields are trimmed
    card: { cardNumber: '5102589999999913', expiry: '10/50', cvv: '123', cardholderName: 'Jane Candy-Smith' },
  });
});

test('shows the server message and disables submit while submitting', () => {
  render(<GuestBookingForm room={room} onSubmit={vi.fn()} submitting serverError="Room is taken" />);

  expect(screen.getByRole('alert')).toHaveTextContent('Room is taken');
  expect(screen.getByRole('button', { name: 'Confirming…' })).toBeDisabled();
});

test('the ID field takes at most 4 characters, and the date of birth cannot be in the future', async () => {
  render(<GuestBookingForm room={room} onSubmit={vi.fn()} submitting={false} serverError={null} maxBirthDate="2026-12-10" />);

  const id = screen.getByLabelText('Government ID (last 4 digits)');
  await userEvent.type(id, '123456');

  expect(id).toHaveValue('1234');
  expect(id).toHaveAttribute('maxlength', '4');
  expect(screen.getByLabelText('Date of birth')).toHaveAttribute('max', '2026-12-10');
  expect(screen.getByLabelText('Date of birth')).toHaveAttribute('type', 'date');
});

test('sends the new identity fields as typed, with no client-side judgement of them', async () => {
  const onSubmit = vi.fn();
  render(<GuestBookingForm room={room} onSubmit={onSubmit} submitting={false} serverError={null} />);

  await userEvent.type(screen.getByLabelText('Phone'), '555');
  await userEvent.type(screen.getByLabelText('Government ID (last 4 digits)'), 'x');
  await fillCard();
  await userEvent.click(screen.getByRole('button', { name: 'Confirm booking' }));

  // Missing names / DOB and a 1-character ID are the server's call, not the form's.
  expect(onSubmit).toHaveBeenCalledWith(
    expect.objectContaining({ firstName: '', lastName: '', govIdLast4: 'x', dateOfBirth: '' }),
  );
});

test('shows the server\'s message next to each rejected field', () => {
  render(
    <GuestBookingForm
      room={room}
      onSubmit={vi.fn()}
      submitting={false}
      serverError="Please check the highlighted details."
      serverFieldErrors={{
        firstName: 'must not be blank',
        govIdLast4: 'Must be exactly 4 letters or digits',
        dateOfBirth: 'The guest must be at least 18 years old',
      }}
    />,
  );

  expect(screen.getByText('must not be blank')).toBeInTheDocument();
  expect(screen.getByText('Must be exactly 4 letters or digits')).toBeInTheDocument();
  expect(screen.getByText('The guest must be at least 18 years old')).toBeInTheDocument();
  expect(screen.getByRole('alert')).toHaveTextContent('Please check the highlighted details.');
});
