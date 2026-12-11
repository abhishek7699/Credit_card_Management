import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { Provider } from 'react-redux';
import { beforeEach, expect, test } from 'vitest';
import { server } from './mocks/server';
import { store } from './store';
import { login, logout } from './features/staff-session/staffSessionSlice';
import App from './App';

function renderAt(path: string) {
  window.history.pushState({}, '', path);
  return render(
    <Provider store={store}>
      <App />
    </Provider>,
  );
}

beforeEach(() => {
  store.dispatch(logout());
});

test('/ is the guest front office, with no login', async () => {
  renderAt('/');
  expect(await screen.findByRole('heading', { name: /welcome/i })).toBeInTheDocument();
  expect(screen.queryByText(/staff sign in/i)).not.toBeInTheDocument();
});

test('an unknown path redirects to the guest front office', async () => {
  renderAt('/dashboard');
  expect(await screen.findByRole('heading', { name: /welcome/i })).toBeInTheDocument();
});

test('/staff shows the staff login screen when signed out', async () => {
  renderAt('/staff');
  expect(await screen.findByText(/staff sign in/i)).toBeInTheDocument();
});

test('once authenticated, /staff shows the shell (Room Board link, Sign out) around the board', async () => {
  server.use(http.get('*/api/v1/rooms/board', () => HttpResponse.json([])));
  store.dispatch(login({ role: 'FRONT_DESK', token: 'tok-app-test' }));

  renderAt('/staff');

  expect(await screen.findByRole('link', { name: 'Room Board' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Sign out' })).toBeInTheDocument();
  expect(await screen.findByRole('heading', { name: 'Room Board' })).toBeInTheDocument();
});

test('Sign out ends the session and shows the login screen again', async () => {
  server.use(http.get('*/api/v1/rooms/board', () => HttpResponse.json([])));
  store.dispatch(login({ role: 'FRONT_DESK', token: 'tok-app-test-2' }));

  renderAt('/staff');
  await screen.findByRole('button', { name: 'Sign out' });
  await userEvent.click(screen.getByRole('button', { name: 'Sign out' }));

  expect(await screen.findByText(/staff sign in/i)).toBeInTheDocument();
});

test('ADMIN can open the dashboard from the nav', async () => {
  server.use(
    http.get('*/api/v1/rooms/board', () => HttpResponse.json([])),
    http.get('*/api/v1/reports/dashboard', () => HttpResponse.json({
      from: '2026-12-01', to: '2026-12-02', currency: 'USD', expenditureLabel: 'Processing fees',
      guestCount: 1, salesCount: 1, revenueExclTax: 10, taxCollected: 1, revenueInclTax: 11, expenditure: 0, netSales: 10, daily: [],
    })),
  );
  store.dispatch(login({ role: 'ADMIN', token: 'tok-app-admin' }));

  renderAt('/staff');
  await userEvent.click(await screen.findByRole('link', { name: 'Dashboard' }));

  expect(await screen.findByRole('heading', { name: 'Dashboard' })).toBeInTheDocument();
  expect(await screen.findByRole('list', { name: 'Key figures' })).toBeInTheDocument();
});

test.each(['FRONT_DESK', 'HOUSEKEEPING'] as const)('%s who opens /staff/dashboard is sent back to the room board', async (role) => {
  server.use(http.get('*/api/v1/rooms/board', () => HttpResponse.json([])));
  store.dispatch(login({ role, token: 'tok-app-other' }));

  renderAt('/staff/dashboard');

  expect(await screen.findByRole('heading', { name: 'Room Board' })).toBeInTheDocument();
  expect(screen.queryByRole('heading', { name: 'Dashboard' })).not.toBeInTheDocument();
});

