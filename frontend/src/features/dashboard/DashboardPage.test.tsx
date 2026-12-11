import { fireEvent, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { Provider } from 'react-redux';
import { beforeEach, expect, test } from 'vitest';
import { server } from '../../mocks/server';
import { store } from '../../store';
import { api } from '../../store/api';
import DashboardPage from './DashboardPage';

// Deliberately inconsistent numbers (net is not revenue minus fees, tax is not incl minus excl): the page must
// show what the server sent and never work anything out itself.
const DASHBOARD = {
  from: '2026-12-01',
  to: '2026-12-02',
  currency: 'USD',
  expenditureLabel: 'Processing fees',
  guestCount: 7,
  salesCount: 5,
  revenueExclTax: 1000.5,
  taxCollected: 123.45,
  revenueInclTax: 4321.09,
  expenditure: 33.33,
  netSales: 999.99,
  daily: [
    { date: '2026-12-01', guestCount: 4, salesCount: 3, revenueExclTax: 600, taxCollected: 70, revenueInclTax: 700, expenditure: 20, netSales: 580 },
    { date: '2026-12-02', guestCount: 5, salesCount: 2, revenueExclTax: 400.5, taxCollected: 53.45, revenueInclTax: 453.95, expenditure: 13.33, netSales: 387.17 },
  ],
};

beforeEach(() => {
  store.dispatch(api.util.resetApiState());
});

function renderPage() {
  return render(
    <Provider store={store}>
      <DashboardPage />
    </Provider>,
  );
}

function card(name: string) {
  const items = within(screen.getByRole('list', { name: 'Key figures' })).getAllByRole('listitem');
  const found = items.find((li) => li.textContent?.startsWith(name));
  if (!found) throw new Error(`no card ${name}`);
  return found;
}

test('shows each figure exactly as the server returned it', async () => {
  server.use(http.get('*/api/v1/reports/dashboard', () => HttpResponse.json(DASHBOARD)));
  renderPage();

  await screen.findByRole('list', { name: 'Key figures' });
  expect(card('Guests')).toHaveTextContent('7');
  expect(card('Sales (checkouts)')).toHaveTextContent('5');
  expect(card('Revenue excl. tax')).toHaveTextContent('$1,000.50');
  expect(card('Tax collected')).toHaveTextContent('$123.45');
  expect(card('Revenue incl. tax')).toHaveTextContent('$4,321.09');
  expect(card('Processing fees')).toHaveTextContent('$33.33');
  expect(card('Net sales')).toHaveTextContent('$999.99');
});

test('the expenditure card uses the label the server sends', async () => {
  server.use(http.get('*/api/v1/reports/dashboard', () =>
    HttpResponse.json({ ...DASHBOARD, expenditureLabel: 'Card fees' })));
  renderPage();

  await screen.findByRole('list', { name: 'Key figures' });
  expect(card('Card fees')).toHaveTextContent('$33.33');
});

test('asks for the last 30 days by default, and for the dates picked when Show is pressed', async () => {
  const asked: string[] = [];
  server.use(http.get('*/api/v1/reports/dashboard', ({ request }) => {
    const url = new URL(request.url);
    asked.push(`${url.searchParams.get('from')}..${url.searchParams.get('to')}`);
    return HttpResponse.json(DASHBOARD);
  }));
  renderPage();
  await screen.findByRole('list', { name: 'Key figures' });
  expect(asked).toHaveLength(1);
  const [first] = asked;
  expect(first).toMatch(/^\d{4}-\d{2}-\d{2}\.\.\d{4}-\d{2}-\d{2}$/);

  fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-11-01' } });
  fireEvent.change(screen.getByLabelText('To'), { target: { value: '2026-11-15' } });
  expect(asked).toHaveLength(1); // nothing is sent until Show
  await userEvent.click(screen.getByRole('button', { name: 'Show' }));

  await screen.findByRole('list', { name: 'Key figures' });
  expect(asked[asked.length - 1]).toBe('2026-11-01..2026-11-15');
});

test('a range the server rejects shows its message and clears the old figures', async () => {
  let reject = false;
  server.use(http.get('*/api/v1/reports/dashboard', () =>
    reject
      ? HttpResponse.json({ error: 'The date range can be at most 366 days' }, { status: 400 })
      : HttpResponse.json(DASHBOARD)));
  renderPage();
  await screen.findByRole('list', { name: 'Key figures' });

  reject = true;
  fireEvent.change(screen.getByLabelText('From'), { target: { value: '2024-01-01' } });
  await userEvent.click(screen.getByRole('button', { name: 'Show' }));

  expect(await screen.findByRole('alert')).toHaveTextContent('The date range can be at most 366 days');
  expect(screen.queryByRole('list', { name: 'Key figures' })).not.toBeInTheDocument();
});

test('a failure with no message from the server shows a general one', async () => {
  server.use(http.get('*/api/v1/reports/dashboard', () => HttpResponse.json({}, { status: 503 })));
  renderPage();

  expect(await screen.findByRole('alert')).toHaveTextContent('The dashboard could not be loaded. Please try again.');
});

test('says it is loading before the first answer', () => {
  server.use(http.get('*/api/v1/reports/dashboard', () => new Promise(() => {})));
  renderPage();

  expect(screen.getByText('Loading the dashboard…')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Loading…' })).toBeDisabled();
});

test('the daily revenue chart has a text equivalent with every day, in both tax views', async () => {
  server.use(http.get('*/api/v1/reports/dashboard', () => HttpResponse.json(DASHBOARD)));
  renderPage();

  const chart = await screen.findByRole('img', { name: /daily revenue including and excluding tax/i });
  expect(chart).toBeInTheDocument();
  const table = screen.getByRole('table', { name: 'Daily revenue' });
  const rows = within(table).getAllByRole('row');
  expect(rows).toHaveLength(3); // header + 2 days
  expect(rows[1]).toHaveTextContent('2026-12-01');
  expect(rows[1]).toHaveTextContent('$600.00');
  expect(rows[1]).toHaveTextContent('$700.00');
  expect(rows[2]).toHaveTextContent('$453.95');
});
