import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { Provider } from 'react-redux';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { server } from '../../mocks/server';
import { publicApi } from '../../store/publicApi';
import { store } from '../../store';
import BookingConfirmation from './BookingConfirmation';
import FrontOffice from './FrontOffice';
import { makeAvailability, makeEstimate, makeRoom } from './testFixtures';
import type { OfferRoom } from './types';

function renderFrontOffice() {
  return render(
    <Provider store={store}>
      <MemoryRouter initialEntries={['/']}>
        <Routes>
          <Route path="/" element={<FrontOffice />} />
          <Route path="/booked/:bookingId" element={<BookingConfirmation />} />
        </Routes>
      </MemoryRouter>
    </Provider>,
  );
}

const ROOM_101 = makeRoom();

function availabilityWith(rooms: unknown[]) {
  return http.get('*/api/v1/public/availability', () =>
    HttpResponse.json(makeAvailability(rooms as OfferRoom[])),
  );
}

async function fillGuestAndCard() {
  await userEvent.type(screen.getByLabelText('First name'), 'Jane');
  await userEvent.type(screen.getByLabelText('Last name'), 'Doe');
  await userEvent.type(screen.getByLabelText('Government ID (last 4 digits)'), '1234');
  fireEvent.change(screen.getByLabelText('Date of birth'), { target: { value: '1990-05-17' } });
  await userEvent.type(screen.getByLabelText('Phone'), '+1 555 0100');
  await userEvent.type(screen.getByLabelText('Card number'), '5102589999999913');
  await userEvent.type(screen.getByLabelText('Expiry (MM/YY)'), '10/50');
  await userEvent.type(screen.getByLabelText('CVV'), '123');
  await userEvent.type(screen.getByLabelText('Name on card'), 'Jane Candy-Smith');
}

function setDates(checkIn: string, checkOut: string) {
  fireEvent.change(screen.getByLabelText('Check-in'), { target: { value: checkIn } });
  fireEvent.change(screen.getByLabelText('Check-out'), { target: { value: checkOut } });
}

beforeEach(() => {
  store.dispatch(publicApi.util.resetApiState());
  // The server's itemized estimate for the chosen room and dates, for every test that opens the booking form.
  server.use(
    http.get('*/api/v1/public/estimate', () =>
      HttpResponse.json({
        roomId: 'room-101', roomNumber: '101', roomType: 'STANDARD', checkIn: '2030-01-10', checkOut: '2030-01-12',
        nights: 2, estimate: makeEstimate(),
      })),
  );
});

afterEach(() => {
  vi.restoreAllMocks();
});

test('greets the guest by their local hour', () => {
  vi.spyOn(Date.prototype, 'getHours').mockReturnValue(9);
  renderFrontOffice();
  expect(screen.getByRole('heading', { name: 'Good morning. Welcome.' })).toBeInTheDocument();
});

test('searching shows each free room with its nightly rate, total and amenities', async () => {
  server.use(availabilityWith([ROOM_101]));
  renderFrontOffice();

  setDates('2030-01-10', '2030-01-12');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));

  const offer = await screen.findByTestId('offer-101');
  expect(offer).toHaveTextContent('$129.00 per night');
  expect(offer).toHaveTextContent('Total for 2 nights: $258.00');
  expect(offer).toHaveTextContent('Wi-Fi');
  expect(offer).toHaveTextContent('Queen bed');
});

test('choosing a room shows the server estimate: each line, the estimated total and the extras note', async () => {
  let asked: URL | null = null;
  server.use(
    availabilityWith([ROOM_101]),
    http.get('*/api/v1/public/estimate', ({ request }) => {
      asked = new URL(request.url);
      return HttpResponse.json({
        roomId: 'room-101', roomNumber: '101', roomType: 'STANDARD', checkIn: '2030-01-10', checkOut: '2030-01-12',
        nights: 2, estimate: makeEstimate(),
      });
    }),
  );
  renderFrontOffice();
  setDates('2030-01-10', '2030-01-12');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));
  await userEvent.click(await screen.findByRole('button', { name: 'Book room 101' }));

  const summary = screen.getByRole('complementary', { name: 'Booking summary' });
  expect(await screen.findByTestId('estimate-total')).toHaveTextContent('$294.43');
  expect(summary).toHaveTextContent('TAX_SALES Sales tax$15.79');
  expect(summary).toHaveTextContent(/extras such as room service or the minibar are added at checkout/i);
  expect(asked!.searchParams.get('roomId')).toBe('room-101');
  expect(asked!.searchParams.get('checkIn')).toBe('2030-01-10');
  expect(asked!.searchParams.get('checkOut')).toBe('2030-01-12');
});

test('shows a message in the summary when the estimate cannot be worked out', async () => {
  server.use(
    availabilityWith([ROOM_101]),
    http.get('*/api/v1/public/estimate', () => HttpResponse.json({ error: 'room not found' }, { status: 404 })),
  );
  renderFrontOffice();
  setDates('2030-01-10', '2030-01-12');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));
  await userEvent.click(await screen.findByRole('button', { name: 'Book room 101' }));

  const summary = screen.getByRole('complementary', { name: 'Booking summary' });
  expect(await within(summary).findByRole('alert')).toBeInTheDocument();
  expect(screen.queryByTestId('estimate-total')).not.toBeInTheDocument();
});

test('asks for both dates before searching', async () => {
  renderFrontOffice();
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));
  expect(screen.getByRole('alert')).toHaveTextContent('Choose a check-in and a check-out date.');
});

test('rejects a check-out that is not after check-in before calling the server', async () => {
  renderFrontOffice();
  setDates('2030-01-12', '2030-01-10');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));
  expect(screen.getByRole('alert')).toHaveTextContent('Check-out must be after check-in.');
});

test('shows the server rule message when the stay is too long', async () => {
  server.use(
    http.get('*/api/v1/public/availability', () =>
      HttpResponse.json({ error: 'a stay can be at most 14 nights (requested 20)' }, { status: 400 })),
  );
  renderFrontOffice();
  setDates('2030-01-10', '2030-01-30');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));

  expect(await screen.findByRole('alert')).toHaveTextContent('A stay can be at most 14 nights (requested 20)');
});

test('clears the old rooms when a later search fails, so a stale room cannot be booked', async () => {
  server.use(availabilityWith([ROOM_101]));
  renderFrontOffice();
  setDates('2030-01-10', '2030-01-12');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));
  expect(await screen.findByRole('button', { name: 'Book room 101' })).toBeInTheDocument();

  server.use(
    http.get('*/api/v1/public/availability', () =>
      HttpResponse.json({ error: 'a stay can be at most 14 nights (requested 20)' }, { status: 400 })),
  );
  setDates('2030-01-10', '2030-01-30');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));

  expect(await screen.findByRole('alert')).toHaveTextContent('A stay can be at most 14 nights');
  expect(screen.queryByRole('button', { name: 'Book room 101' })).not.toBeInTheDocument();
});

test('says so when no room is free for the dates', async () => {
  server.use(availabilityWith([]));
  renderFrontOffice();
  setDates('2030-01-10', '2030-01-12');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));

  expect(await screen.findByText(/no rooms are free for those dates/i)).toBeInTheDocument();
});

test('a guest can book a room and lands on the confirmation with the reference', async () => {
  let posted: unknown = null;
  server.use(
    availabilityWith([ROOM_101]),
    http.post('*/api/v1/public/bookings', async ({ request }) => {
      posted = await request.json();
      return HttpResponse.json(
        {
          bookingId: 'b-123',
          status: 'CONFIRMED',
          roomNumber: '101',
          roomType: 'STANDARD',
          checkIn: '2030-01-10',
          checkOut: '2030-01-12',
          nights: 2,
          total: 258,
          payAtCheckout: true,
        },
        { status: 201 },
      );
    }),
  );
  renderFrontOffice();
  setDates('2030-01-10', '2030-01-12');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));
  await userEvent.click(await screen.findByRole('button', { name: 'Book room 101' }));

  await fillGuestAndCard();
  await userEvent.click(screen.getByRole('button', { name: 'Confirm booking' }));

  expect(await screen.findByRole('heading', { name: 'Booking confirmed' })).toBeInTheDocument();
  expect(screen.getByTestId('booking-reference')).toHaveTextContent('b-123');
  expect(screen.getByText(/pay at checkout/i)).toBeInTheDocument();
  expect(posted).toEqual({
    roomId: 'room-101',
    checkIn: '2030-01-10',
    checkOut: '2030-01-12',
    firstName: 'Jane',
    lastName: 'Doe',
    govIdLast4: '1234',
    dateOfBirth: '1990-05-17',
    guestPhone: '+1 555 0100',
    guestEmail: null,
    adults: 1,
    children: 0,
    card: { cardNumber: '5102589999999913', expiry: '10/50', cvv: '123', cardholderName: 'Jane Candy-Smith' },
  });
  // The card was in that request; once it settles it must not linger in the app's store.
  expect(JSON.stringify(store.getState())).not.toContain('5102589999999913');
});

test('a room taken in the meantime shows a clear message and the guest stays on the form', async () => {
  server.use(
    availabilityWith([ROOM_101]),
    http.post('*/api/v1/public/bookings', () => HttpResponse.json({}, { status: 409 })),
  );
  renderFrontOffice();
  setDates('2030-01-10', '2030-01-12');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));
  await userEvent.click(await screen.findByRole('button', { name: 'Book room 101' }));
  await fillGuestAndCard();
  await userEvent.click(screen.getByRole('button', { name: 'Confirm booking' }));

  await waitFor(() =>
    expect(screen.getByRole('alert')).toHaveTextContent('That room was just booked for those dates'));
  expect(screen.getByRole('button', { name: 'Confirm booking' })).toBeInTheDocument();
});

test('the server\'s field errors for the identity fields show next to each field', async () => {
  server.use(
    availabilityWith([ROOM_101]),
    http.post('*/api/v1/public/bookings', () =>
      HttpResponse.json(
        { govIdLast4: 'Must be exactly 4 letters or digits', dateOfBirth: 'The guest must be at least 18 years old' },
        { status: 400 },
      ),
    ),
  );
  renderFrontOffice();
  setDates('2030-01-10', '2030-01-12');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));
  await userEvent.click(await screen.findByRole('button', { name: 'Book room 101' }));
  await fillGuestAndCard();
  await userEvent.click(screen.getByRole('button', { name: 'Confirm booking' }));

  expect(await screen.findByText('Must be exactly 4 letters or digits')).toBeInTheDocument();
  expect(screen.getByText('The guest must be at least 18 years old')).toBeInTheDocument();
  expect(screen.getByRole('alert')).toHaveTextContent('Please check the highlighted details.');
  // The typed details are still there to correct.
  expect(screen.getByLabelText('First name')).toHaveValue('Jane');
});

test('a card that cannot be verified is rejected with a clear message, and the card is not kept', async () => {
  server.use(
    availabilityWith([ROOM_101]),
    http.post('*/api/v1/public/bookings', () =>
      HttpResponse.json(
        { error: "We couldn't verify your card. Please check the card details or use a different card." },
        { status: 422 },
      ),
    ),
  );
  renderFrontOffice();
  setDates('2030-01-10', '2030-01-12');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));
  await userEvent.click(await screen.findByRole('button', { name: 'Book room 101' }));
  await fillGuestAndCard();
  await userEvent.click(screen.getByRole('button', { name: 'Confirm booking' }));

  await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent("We couldn't verify your card"));
  expect(screen.queryByRole('heading', { name: 'Booking confirmed' })).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Confirm booking' })).toBeInTheDocument();
  expect(JSON.stringify(store.getState())).not.toContain('5102589999999913');
});

async function searchJan10to12() {
  setDates('2030-01-10', '2030-01-12');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));
}

test('filters are sent to the server, which does the filtering', async () => {
  const urls: URL[] = [];
  server.use(
    http.get('*/api/v1/public/availability', ({ request }) => {
      urls.push(new URL(request.url));
      return HttpResponse.json(makeAvailability([ROOM_101]));
    }),
  );
  renderFrontOffice();
  await searchJan10to12();
  await screen.findByTestId('offer-101');
  expect(urls[0]!.searchParams.has('roomType')).toBe(false);

  await userEvent.selectOptions(screen.getByLabelText('Room type'), 'DELUXE');
  await userEvent.selectOptions(screen.getByLabelText('View'), 'CITY');
  await userEvent.selectOptions(screen.getByLabelText('Guests'), '3');
  fireEvent.change(screen.getByLabelText('Max price per night', { selector: 'input' }), { target: { value: '200' } });

  await waitFor(() => {
    const last = urls[urls.length - 1]!.searchParams;
    expect(last.get('roomType')).toBe('DELUXE');
    expect(last.get('view')).toBe('CITY');
    expect(last.get('guests')).toBe('3');
    expect(last.get('maxPrice')).toBe('200');
  });
  // the controls stay put while the filtered list reloads
  expect(screen.getByRole('form', { name: 'Filter rooms' })).toBeInTheDocument();
});

test('says nothing matches when the filters exclude every free room, and Clear filters brings them back', async () => {
  server.use(
    http.get('*/api/v1/public/availability', ({ request }) => {
      const filtered = new URL(request.url).searchParams.has('roomType');
      return HttpResponse.json(makeAvailability(filtered ? [] : [ROOM_101], { totalAvailable: 1 }));
    }),
  );
  renderFrontOffice();
  await searchJan10to12();
  await screen.findByTestId('offer-101');

  await userEvent.selectOptions(screen.getByLabelText('Room type'), 'DELUXE');
  expect(await screen.findByText(/no rooms match your filters/i)).toBeInTheDocument();

  await userEvent.click(screen.getAllByRole('button', { name: 'Clear filters' })[0]!);
  expect(await screen.findByTestId('offer-101')).toBeInTheDocument();
});

test('a new search starts with no filters', async () => {
  server.use(availabilityWith([ROOM_101]));
  renderFrontOffice();
  await searchJan10to12();
  await screen.findByTestId('offer-101');
  await userEvent.selectOptions(screen.getByLabelText('Room type'), 'DELUXE');

  setDates('2030-01-10', '2030-01-13');
  await userEvent.click(screen.getByRole('button', { name: 'Search rooms' }));

  await waitFor(() => expect(screen.getByLabelText('Room type')).toHaveValue(''));
});

test('View details opens the room, and Book this room moves on to the summary and the form', async () => {
  server.use(availabilityWith([ROOM_101]));
  renderFrontOffice();
  await searchJan10to12();
  await userEvent.click(await screen.findByRole('button', { name: 'View details for room 101' }));

  expect(screen.getByRole('dialog', { name: 'Room 101' })).toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: 'Book this room' }));

  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  expect(screen.getByRole('form', { name: 'Your details for room 101' })).toBeInTheDocument();
  expect(screen.getByRole('complementary', { name: 'Booking summary' })).toBeInTheDocument();
});

test('closing the room details leaves the list as it was', async () => {
  server.use(availabilityWith([ROOM_101]));
  renderFrontOffice();
  await searchJan10to12();
  await userEvent.click(await screen.findByRole('button', { name: 'View details for room 101' }));
  await userEvent.click(screen.getByRole('button', { name: 'Close room details' }));

  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  expect(screen.getByTestId('offer-101')).toBeInTheDocument();
});

test('the summary shows the nights, the rate and the estimated total from the server; a different room can be chosen', async () => {
  server.use(availabilityWith([ROOM_101]));
  renderFrontOffice();
  await searchJan10to12();
  await userEvent.click(await screen.findByRole('button', { name: 'Book room 101' }));

  const summary = screen.getByRole('complementary', { name: 'Booking summary' });
  expect(summary).toHaveTextContent('2 nights');
  expect(summary).toHaveTextContent('$129.00 per night');
  expect(await screen.findByTestId('estimate-total')).toHaveTextContent('$294.43');

  await userEvent.click(screen.getByRole('button', { name: 'Choose a different room' }));
  expect(screen.queryByRole('form', { name: /your details/i })).not.toBeInTheDocument();
});

test('choosing a room hands the page to the booking step, and choosing another brings the list back', async () => {
  const urls: string[] = [];
  server.use(
    http.get('*/api/v1/public/availability', ({ request }) => {
      urls.push(request.url);
      return HttpResponse.json(makeAvailability([ROOM_101]));
    }),
  );
  renderFrontOffice();
  await searchJan10to12();
  await userEvent.click(await screen.findByRole('button', { name: 'Book room 101' }));

  expect(screen.queryByRole('form', { name: 'Filter rooms' })).not.toBeInTheDocument();
  expect(screen.queryByTestId('offer-101')).not.toBeInTheDocument();

  await userEvent.click(screen.getByRole('button', { name: 'Choose a different room' }));

  expect(await screen.findByTestId('offer-101')).toBeInTheDocument();
  expect(screen.getByRole('form', { name: 'Filter rooms' })).toBeInTheDocument();
  expect(urls).toHaveLength(1); // the list came from the cache, not another request
});

test('shows loading placeholders while the first search runs', async () => {
  let release: () => void = () => {};
  const gate = new Promise<void>((resolve) => (release = resolve));
  server.use(
    http.get('*/api/v1/public/availability', async () => {
      await gate;
      return HttpResponse.json(makeAvailability([ROOM_101]));
    }),
  );
  renderFrontOffice();
  await searchJan10to12();

  expect(await screen.findByText('Checking availability…')).toBeInTheDocument();
  release();
  expect(await screen.findByTestId('offer-101')).toBeInTheDocument();
  expect(screen.queryByText('Checking availability…')).not.toBeInTheDocument();
});

test('a server failure shows an error and a Try again button that searches once more', async () => {
  let calls = 0;
  server.use(
    http.get('*/api/v1/public/availability', () => {
      calls += 1;
      return calls === 1
        ? HttpResponse.json({}, { status: 500 })
        : HttpResponse.json(makeAvailability([ROOM_101]));
    }),
  );
  renderFrontOffice();
  await searchJan10to12();

  expect(await screen.findByRole('alert')).toHaveTextContent('Something went wrong. Please try again.');
  await userEvent.click(screen.getByRole('button', { name: 'Try again' }));

  expect(await screen.findByTestId('offer-101')).toBeInTheDocument();
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
});

test('a room that sleeps fewer guests than asked for shows the server message on the form', async () => {
  server.use(
    availabilityWith([ROOM_101]),
    http.post('*/api/v1/public/bookings', () =>
      HttpResponse.json({ error: 'room 101 sleeps at most 2 guests (requested 3)' }, { status: 400 })),
  );
  renderFrontOffice();
  await searchJan10to12();
  await userEvent.click(await screen.findByRole('button', { name: 'Book room 101' }));
  await fillGuestAndCard();
  await userEvent.click(screen.getByRole('button', { name: 'Confirm booking' }));

  await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('Room 101 sleeps at most 2 guests'));
});
