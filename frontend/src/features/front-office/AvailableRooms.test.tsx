import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test, vi } from 'vitest';
import { AvailableRooms } from './AvailableRooms';
import { makeRoom } from './testFixtures';

const rooms = [
  makeRoom(),
  makeRoom({
    roomId: 'r2',
    roomNumber: '301',
    roomType: 'SUITE',
    nightlyRate: 259,
    total: 777,
    breakfastIncluded: true,
    photos: [],
  }),
];

function renderList(overrides: Partial<React.ComponentProps<typeof AvailableRooms>> = {}) {
  const props = {
    rooms,
    nights: 3,
    totalAvailable: 2,
    filtered: false,
    onSelect: vi.fn(),
    onDetails: vi.fn(),
    onClearFilters: vi.fn(),
    ...overrides,
  };
  render(<AvailableRooms {...props} />);
  return props;
}

test('shows photo, key facts, amenities, nightly rate and stay total for each room', () => {
  renderList();

  const first = screen.getByTestId('offer-101');
  expect(first).toHaveTextContent('$129.00 per night');
  expect(first).toHaveTextContent('Total for 3 nights:');
  expect(first).toHaveTextContent('Standard');
  expect(screen.getByRole('img', { name: 'Room 101, queen bed' })).toBeInTheDocument();
  expect(screen.getByRole('list', { name: 'Key facts for room 101' })).toHaveTextContent('Queen bed');
  expect(screen.getByRole('list', { name: 'Key facts for room 101' })).toHaveTextContent('24 m²');
  expect(screen.getByRole('list', { name: 'Key facts for room 101' })).toHaveTextContent('Sleeps 2');
  expect(screen.getByRole('list', { name: 'Key facts for room 101' })).toHaveTextContent('Garden view');
  expect(screen.getByRole('list', { name: 'Amenities in room 101' })).toHaveTextContent('Air conditioning');
  expect(screen.getByRole('status')).toHaveTextContent('2 rooms for 3 nights');
});

test('says whether breakfast is included', () => {
  renderList();
  expect(screen.getByRole('list', { name: 'Amenities in room 101' })).toHaveTextContent('Breakfast not included');
  expect(screen.getByRole('list', { name: 'Amenities in room 301' })).toHaveTextContent('Breakfast included');
});

test('a room without photos still renders its card', () => {
  renderList();
  expect(screen.getByTestId('offer-301')).toBeInTheDocument();
});

test('uses the singular for a one-night stay and a single room', () => {
  renderList({ rooms: rooms.slice(0, 1), nights: 1, totalAvailable: 1 });
  expect(screen.getByTestId('offer-101')).toHaveTextContent('Total for 1 night:');
  expect(screen.getByRole('status')).toHaveTextContent('1 room for 1 night');
});

test('selecting a room hands that room to the caller', async () => {
  const props = renderList();
  await userEvent.click(screen.getByRole('button', { name: 'Book room 301' }));
  expect(props.onSelect).toHaveBeenCalledWith(rooms[1]);
});

test('View details hands that room to the caller', async () => {
  const props = renderList();
  await userEvent.click(screen.getByRole('button', { name: 'View details for room 101' }));
  expect(props.onDetails).toHaveBeenCalledWith(rooms[0]);
});

test('says so when nothing is free for the dates', () => {
  renderList({ rooms: [], totalAvailable: 0 });
  expect(screen.getByText(/no rooms are free for those dates/i)).toBeInTheDocument();
});

test('says nothing matches when rooms are free but the filters exclude them, and offers to clear them', async () => {
  const props = renderList({ rooms: [], totalAvailable: 5, filtered: true });
  expect(screen.getByText(/no rooms match your filters/i)).toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
  expect(props.onClearFilters).toHaveBeenCalled();
});

test('shows no clear button when nothing matches but no filter is set', () => {
  renderList({ rooms: [], totalAvailable: 5, filtered: false });
  expect(screen.queryByRole('button', { name: 'Clear filters' })).not.toBeInTheDocument();
});
