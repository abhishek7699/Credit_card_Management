import { render, screen, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { Provider } from 'react-redux';
import { beforeEach, expect, test } from 'vitest';
import { server } from '../../mocks/server';
import { store } from '../../store';
import { api } from '../../store/api';
import { BillTable } from './BillTable';

// The numbers below are deliberately NOT the sum of each other where it would show: the component must
// display what the endpoint says, not recompute it.
const BILL = {
  bookingId: 'b1',
  currency: 'USD',
  lines: [
    { costCode: 'ROOM', description: 'Room charge', amount: 238, tax: false },
    { costCode: 'SVC', description: 'Service fee', amount: 4.76, tax: false },
    { costCode: 'EXTRA_MINIBAR', description: 'Minibar', amount: 24.5, tax: false },
    { costCode: 'TAX_SALES', description: 'Sales tax', amount: 14.57, tax: true },
    { costCode: 'TAX_OCC', description: 'Occupancy tax', amount: 14.28, tax: true },
  ],
  subtotal: 1111.11,
  totalTax: 222.22,
  grandTotal: 3333.33,
  balanceDue: 3333.33,
};

beforeEach(() => {
  store.dispatch(api.util.resetApiState());
});

function renderTable() {
  return render(
    <Provider store={store}>
      <BillTable bookingId="b1" />
    </Provider>,
  );
}

test('shows each line with its cost code, description and amount, then subtotal, taxes and total as the server sent them', async () => {
  server.use(http.get('*/api/v1/bookings/b1/bill', () => HttpResponse.json(BILL)));
  renderTable();

  const table = await screen.findByRole('table', { name: 'Bill' });
  const rows = within(table).getAllByRole('row');
  expect(rows).toHaveLength(1 + 5 + 3); // header, five lines, subtotal/taxes/total
  expect(within(rows[1]!).getByText('ROOM')).toBeInTheDocument();
  expect(within(rows[1]!).getByText('Room charge')).toBeInTheDocument();
  expect(within(rows[1]!).getByText('$238.00')).toBeInTheDocument();
  expect(within(rows[4]!).getByText('TAX_SALES')).toBeInTheDocument();
  expect(within(rows[4]!).getByText('$14.57')).toBeInTheDocument();
  expect(within(table).getByRole('row', { name: /subtotal/i })).toHaveTextContent('$1,111.11');
  expect(within(table).getByRole('row', { name: /taxes/i })).toHaveTextContent('$222.22');
  expect(within(table).getByRole('row', { name: /^total\b/i })).toHaveTextContent('$3,333.33');
});

test('says so when the bill cannot be loaded', async () => {
  server.use(http.get('*/api/v1/bookings/b1/bill', () => HttpResponse.json({ error: 'boom' }, { status: 500 })));
  renderTable();

  expect(await screen.findByRole('alert')).toHaveTextContent('The itemized bill could not be loaded.');
});
