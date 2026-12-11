import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { Provider } from 'react-redux';
import { beforeEach, expect, test, vi } from 'vitest';
import { server } from '../../mocks/server';
import { store } from '../../store';
import { bookingApi } from '../booking/bookingApi';
import { RoomActionPanel } from './RoomActionPanel';
import type { Booking, RoomBoardEntry } from '../../types/staff';

function entry(overrides: Partial<RoomBoardEntry>): RoomBoardEntry {
  return {
    roomId: 'r1',
    roomNumber: '101',
    position: 1,
    status: 'VACANT_CLEAN',
    guestName: null,
    checkIn: null,
    checkOut: null,
    currentBookingId: null,
    arrivingBookingId: null,
    arrivingGuestName: null,
    hasBalanceDue: null,
    ...overrides,
  };
}

function booking(overrides: Partial<Booking> = {}): Booking {
  return {
    bookingId: 'b-current',
    roomId: 'r1',
    firstName: 'Jane',
    lastName: 'Doe',
    guestPhone: '+1-555-0100',
    guestEmail: null,
    visitingFrom: null,
    adults: 1,
    children: 0,
    checkIn: '2026-12-01',
    checkOut: '2026-12-03',
    expectedArrivalTime: null,
    expectedDepartureTime: null,
    notes: null,
    status: 'CHECKED_IN',
    cancellationReason: null,
    charges: [],
    balanceDue: 0,
    ...overrides,
  };
}

function renderPanel(room: RoomBoardEntry, role: 'FRONT_DESK' | 'HOUSEKEEPING' | 'ADMIN', onClose = vi.fn()) {
  return render(
    <Provider store={store}>
      <RoomActionPanel room={room} role={role} onClose={onClose} />
    </Provider>,
  );
}

beforeEach(() => {
  store.dispatch(bookingApi.util.resetApiState());
});

test('a room with an arriving-today booking offers check-in for Front Desk, even while still VACANT_CLEAN, with the full guest record (FR-023)', async () => {
  server.use(
    http.get('*/api/v1/bookings/b-arriving', () =>
      HttpResponse.json(booking({ bookingId: 'b-arriving', firstName: 'John', lastName: 'Smith', status: 'CONFIRMED' })),
    ),
  );
  renderPanel(
    entry({ status: 'VACANT_CLEAN', arrivingBookingId: 'b-arriving', arrivingGuestName: 'John Smith' }),
    'FRONT_DESK',
  );
  expect(await screen.findByText(/john smith is arriving today/i)).toBeInTheDocument();
  expect(screen.getByText('+1-555-0100')).toBeInTheDocument();
  expect(screen.queryByLabelText(/first name/i)).not.toBeInTheDocument();
});

test('a vacant room with no arriving booking offers the booking form for Front Desk', () => {
  renderPanel(entry({ status: 'VACANT_CLEAN' }), 'FRONT_DESK');
  expect(screen.getByLabelText(/first name/i)).toBeInTheDocument();
});

test('a room with an arriving-today booking offers no check-in for Housekeeping, only status changes', () => {
  renderPanel(
    entry({ status: 'VACANT_CLEAN', arrivingBookingId: 'b-arriving', arrivingGuestName: 'John Smith' }),
    'HOUSEKEEPING',
  );
  expect(screen.queryByText(/arriving today/i)).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: /mark dirty/i })).toBeInTheDocument();
});

test('an OCCUPIED room offers check-out for Front Desk, once the booking detail loads', async () => {
  server.use(http.get('*/api/v1/bookings/b-current', () => HttpResponse.json(booking())));
  renderPanel(
    entry({ status: 'OCCUPIED', currentBookingId: 'b-current', guestName: 'Jane Doe' }),
    'FRONT_DESK',
  );

  expect(screen.getByText(/loading/i)).toBeInTheDocument();
  expect(await screen.findByText(/jane doe is currently occupying/i)).toBeInTheDocument();
});

test('an OCCUPIED room also renders the charges panel for Front Desk', async () => {
  server.use(
    http.get('*/api/v1/bookings/b-current', () =>
      HttpResponse.json(
        booking({
          charges: [
            { chargeId: 'c1', type: 'MINIBAR', description: 'Soda', amount: 6, createdAt: '2026-10-30T19:00:00Z' },
          ],
          balanceDue: 6,
        }),
      ),
    ),
    http.get('*/api/v1/bookings/b-current/bill', () =>
      HttpResponse.json({
        bookingId: 'b-current', currency: 'USD', lines: [], subtotal: 0, totalTax: 0, grandTotal: 6, balanceDue: 6,
      }),
    ),
  );
  renderPanel(
    entry({ status: 'OCCUPIED', currentBookingId: 'b-current', guestName: 'Jane Doe' }),
    'FRONT_DESK',
  );

  expect(await screen.findByText('Soda')).toBeInTheDocument();
  expect(screen.getByText(/balance due: \$6\.00/i)).toBeInTheDocument();
});

test('an OCCUPIED room also shows the full guest record (FR-023)', async () => {
  server.use(
    http.get('*/api/v1/bookings/b-current', () =>
      HttpResponse.json(booking({ guestEmail: 'jane@example.com', adults: 2, children: 1 })),
    ),
  );
  renderPanel(
    entry({ status: 'OCCUPIED', currentBookingId: 'b-current', guestName: 'Jane Doe' }),
    'FRONT_DESK',
  );

  expect(await screen.findByText('jane@example.com')).toBeInTheDocument();
  expect(screen.getByText(/2 adults, 1 child\b/i)).toBeInTheDocument();
});

test('an OCCUPIED room offers nothing for Housekeeping', () => {
  renderPanel(
    entry({ status: 'OCCUPIED', currentBookingId: 'b-current', guestName: 'Jane Doe' }),
    'HOUSEKEEPING',
  );
  expect(screen.queryByText(/currently occupying/i)).not.toBeInTheDocument();
  expect(screen.getByText(/nothing to do for this room/i)).toBeInTheDocument();
});

test('an OCCUPIED room with a same-day arrival still offers check-out, not check-in (check-in cannot succeed yet)', async () => {
  server.use(http.get('*/api/v1/bookings/b-current', () => HttpResponse.json(booking())));
  renderPanel(
    entry({
      status: 'OCCUPIED',
      currentBookingId: 'b-current',
      guestName: 'Jane Doe',
      arrivingBookingId: 'b-arriving',
      arrivingGuestName: 'John Smith',
    }),
    'FRONT_DESK',
  );

  expect(await screen.findByText(/jane doe is currently occupying/i)).toBeInTheDocument();
  expect(screen.queryByText(/john smith is arriving today/i)).not.toBeInTheDocument();
});

test('Front Desk can see a DIRTY room but is not offered any status change', () => {
  renderPanel(entry({ status: 'DIRTY' }), 'FRONT_DESK');
  expect(screen.queryByRole('button', { name: /mark/i })).not.toBeInTheDocument();
  expect(screen.getByText(/only housekeeping can change/i)).toBeInTheDocument();
});

test('Admin is offered status changes on a DIRTY room, and both booking and status on a clean one', () => {
  const { unmount } = renderPanel(entry({ status: 'DIRTY' }), 'ADMIN');
  expect(screen.getByRole('button', { name: /mark clean/i })).toBeInTheDocument();
  unmount();
  renderPanel(entry({ status: 'VACANT_CLEAN' }), 'ADMIN');
  expect(screen.getByLabelText(/first name/i)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /mark maintenance/i })).toBeInTheDocument();
});

test('a MAINTENANCE room can be marked dirty as well as clean', () => {
  renderPanel(entry({ status: 'MAINTENANCE' }), 'HOUSEKEEPING');
  expect(screen.getByRole('button', { name: /mark dirty/i })).toBeInTheDocument();
});

test('a DIRTY room offers a status-change action for Housekeeping too', () => {
  renderPanel(entry({ status: 'DIRTY' }), 'HOUSEKEEPING');
  expect(screen.getByRole('button', { name: /mark clean/i })).toBeInTheDocument();
});

test('a MAINTENANCE room offers a status-change action for Housekeeping', () => {
  renderPanel(entry({ status: 'MAINTENANCE' }), 'HOUSEKEEPING');
  expect(screen.getByRole('button', { name: /mark clean/i })).toBeInTheDocument();
});

test('renders the room number and calls onClose from the close button', async () => {
  const onClose = vi.fn();
  renderPanel(entry({ roomNumber: '305' }), 'HOUSEKEEPING', onClose);
  expect(screen.getByText('Room 305')).toBeInTheDocument();

  await userEvent.click(screen.getByRole('button', { name: /close panel/i }));
  expect(onClose).toHaveBeenCalledTimes(1);
});

test('calls onClose when the backdrop is clicked', async () => {
  const onClose = vi.fn();
  const { container } = renderPanel(entry({}), 'HOUSEKEEPING', onClose);
  const backdrop = container.querySelector('[aria-hidden="true"]');
  expect(backdrop).not.toBeNull();

  await userEvent.click(backdrop!);
  expect(onClose).toHaveBeenCalledTimes(1);
});
