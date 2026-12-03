import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test, vi } from 'vitest';
import { FilterBar } from './FilterBar';
import { NO_FILTERS, hasFilters } from './filters';
import { makeFacets } from './testFixtures';

function renderBar(filters = NO_FILTERS, facets = makeFacets()) {
  const onChange = vi.fn();
  render(<FilterBar facets={facets} filters={filters} onChange={onChange} />);
  return onChange;
}

test('offers only the types, views and guest counts the server says are free', () => {
  renderBar();
  expect(screen.getByRole('option', { name: 'Deluxe' })).toBeInTheDocument();
  expect(screen.queryByRole('option', { name: 'Suite' })).not.toBeInTheDocument();
  expect(screen.getByRole('option', { name: 'City view' })).toBeInTheDocument();
  expect(screen.getByRole('option', { name: '1 guest' })).toBeInTheDocument();
  expect(screen.getByRole('option', { name: '4 guests' })).toBeInTheDocument();
  expect(screen.queryByRole('option', { name: '5 guests' })).not.toBeInTheDocument();
});

test('choosing a type, a view and a guest count reports the choice', async () => {
  const onChange = renderBar();
  await userEvent.selectOptions(screen.getByLabelText('Room type'), 'DELUXE');
  expect(onChange).toHaveBeenLastCalledWith({ ...NO_FILTERS, roomType: 'DELUXE' });
  await userEvent.selectOptions(screen.getByLabelText('View'), 'GARDEN');
  expect(onChange).toHaveBeenLastCalledWith({ ...NO_FILTERS, view: 'GARDEN' });
  await userEvent.selectOptions(screen.getByLabelText('Guests'), '3');
  expect(onChange).toHaveBeenLastCalledWith({ ...NO_FILTERS, guests: 3 });
  await userEvent.selectOptions(screen.getByLabelText('Guests'), 'Any number');
  expect(onChange).toHaveBeenLastCalledWith({ ...NO_FILTERS, guests: null });
});

test('the price slider sets a ceiling, and the top of the range means no limit', () => {
  const onChange = renderBar();
  const slider = screen.getByLabelText('Max price per night', { selector: 'input' });
  fireEvent.change(slider, { target: { value: '180' } });
  expect(onChange).toHaveBeenLastCalledWith({ ...NO_FILTERS, maxPrice: 180 });
});

test('moving the slider back to the top of the range clears the price limit', () => {
  const onChange = renderBar({ ...NO_FILTERS, maxPrice: 180 });
  fireEvent.change(screen.getByLabelText('Max price per night', { selector: 'input' }), { target: { value: '249' } });
  expect(onChange).toHaveBeenLastCalledWith({ ...NO_FILTERS, maxPrice: null });
});

test('shows the current price ceiling', () => {
  renderBar({ ...NO_FILTERS, maxPrice: 180 });
  expect(screen.getByText('$180.00')).toBeInTheDocument();
});

test('hides the price slider when every room costs the same', () => {
  renderBar(NO_FILTERS, makeFacets({ minNightlyRate: 129, maxNightlyRate: 129 }));
  expect(screen.queryByLabelText('Max price per night', { selector: 'input' })).not.toBeInTheDocument();
});

test('Clear filters appears only once a filter is set, and resets all of them', async () => {
  const { unmount } = render(<FilterBar facets={makeFacets()} filters={NO_FILTERS} onChange={vi.fn()} />);
  expect(screen.queryByRole('button', { name: 'Clear filters' })).not.toBeInTheDocument();
  unmount();
  const onChange = renderBar({ roomType: 'DELUXE', view: '', guests: null, maxPrice: null });
  await userEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
  expect(onChange).toHaveBeenCalledWith(NO_FILTERS);
});

test('hasFilters is true for any single filter', () => {
  expect(hasFilters(NO_FILTERS)).toBe(false);
  expect(hasFilters({ ...NO_FILTERS, view: 'CITY' })).toBe(true);
  expect(hasFilters({ ...NO_FILTERS, guests: 2 })).toBe(true);
  expect(hasFilters({ ...NO_FILTERS, maxPrice: 150 })).toBe(true);
});

test('submitting the filter form does not reload the page', () => {
  renderBar();
  const form = screen.getByRole('form', { name: 'Filter rooms' });
  expect(fireEvent.submit(form)).toBe(false); // preventDefault was called
});
