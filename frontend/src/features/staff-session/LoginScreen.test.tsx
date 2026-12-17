import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Provider } from 'react-redux';
import { beforeEach, expect, test, vi } from 'vitest';
import { store } from '../../store';
import { logout } from './staffSessionSlice';
import { LoginScreen } from './LoginScreen';

const mockTrigger = vi.fn();
const mockMutationState: { isLoading: boolean; isError: boolean; error?: unknown } = {
  isLoading: false,
  isError: false,
};

vi.mock('./staffAuthApi', () => ({
  useStaffLoginMutation: () => [mockTrigger, mockMutationState],
}));

function renderScreen() {
  return render(
    <Provider store={store}>
      <LoginScreen />
    </Provider>,
  );
}

async function typePassword(value = 'pw-test') {
  await userEvent.type(screen.getByLabelText(/password/i), value);
}

beforeEach(() => {
  store.dispatch(logout());
  mockMutationState.isLoading = false;
  mockMutationState.isError = false;
  mockMutationState.error = undefined;
  mockTrigger.mockReset();
  mockTrigger.mockReturnValue({ unwrap: () => Promise.resolve({ token: 'tok-login' }) });
});

test('renders both roles, defaulting to Front Desk', () => {
  renderScreen();
  expect(screen.getByLabelText(/front desk/i)).toBeChecked();
  expect(screen.getByLabelText(/housekeeping/i)).not.toBeChecked();
});

test('renders the app name', () => {
  renderScreen();
  expect(screen.getByText('Hotel Payment App')).toBeInTheDocument();
});

test('selecting Housekeeping and submitting calls login with that role', async () => {
  renderScreen();
  await userEvent.click(screen.getByLabelText(/housekeeping/i));
  await typePassword();
  await userEvent.click(screen.getByRole('button', { name: /sign in/i }));
  expect(mockTrigger).toHaveBeenCalledWith({ role: 'HOUSEKEEPING', password: 'pw-test' });
});

test('selecting Admin and submitting calls login with that role', async () => {
  renderScreen();
  await userEvent.click(screen.getByLabelText(/admin/i));
  await typePassword();
  await userEvent.click(screen.getByRole('button', { name: /sign in/i }));
  expect(mockTrigger).toHaveBeenCalledWith({ role: 'ADMIN', password: 'pw-test' });
});

test('submitting with the default role calls login with FRONT_DESK', async () => {
  renderScreen();
  await typePassword();
  await userEvent.click(screen.getByRole('button', { name: /sign in/i }));
  expect(mockTrigger).toHaveBeenCalledWith({ role: 'FRONT_DESK', password: 'pw-test' });
});

test('the password field is masked and signing in without one does not call login', async () => {
  renderScreen();
  expect(screen.getByLabelText(/password/i)).toHaveAttribute('type', 'password');
  await userEvent.click(screen.getByRole('button', { name: /sign in/i }));
  expect(mockTrigger).not.toHaveBeenCalled();
});

test('a successful login dispatches staffSession/login with the returned token', async () => {
  renderScreen();
  await typePassword();
  await userEvent.click(screen.getByRole('button', { name: /sign in/i }));
  expect(store.getState().staffSession).toEqual({
    role: 'FRONT_DESK',
    token: 'tok-login',
    status: 'authenticated',
  });
});

test('a failed login shows an inline error and does not change session state', async () => {
  mockMutationState.isError = true;
  mockTrigger.mockReturnValue({ unwrap: () => Promise.reject(new Error('rejected')) });
  renderScreen();
  await typePassword();
  await userEvent.click(screen.getByRole('button', { name: /sign in/i }));
  expect(screen.getByRole('alert')).toHaveTextContent(/didn't work/i);
  expect(store.getState().staffSession.status).toBe('anonymous');
});

test('a 401 from the login service says the password is wrong and signs nobody in', async () => {
  mockMutationState.isError = true;
  mockMutationState.error = { status: 401, data: { error: 'invalid credentials' } };
  mockTrigger.mockReturnValue({ unwrap: () => Promise.reject(mockMutationState.error) });
  renderScreen();
  await typePassword('wrong');
  await userEvent.click(screen.getByRole('button', { name: /sign in/i }));
  expect(screen.getByRole('alert')).toHaveTextContent(/wrong password/i);
  expect(store.getState().staffSession.status).toBe('anonymous');
});

test('submit button is disabled and shows a loading label while signing in', () => {
  mockMutationState.isLoading = true;
  renderScreen();
  const btn = screen.getByRole('button', { name: /signing in/i });
  expect(btn).toBeDisabled();
});
