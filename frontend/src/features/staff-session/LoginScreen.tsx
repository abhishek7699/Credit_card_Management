import { useState } from 'react';
import { useAppDispatch } from '../../store';
import { useStaffLoginMutation } from './staffAuthApi';
import { login } from './staffSessionSlice';
import { alertError, btnPrimary, fieldLabel, input } from '../../components/ui';
import type { StaffRole } from '../../types/staff';

const ROLES: { value: StaffRole; label: string }[] = [
  { value: 'FRONT_DESK', label: 'Front Desk' },
  { value: 'HOUSEKEEPING', label: 'Housekeeping' },
  { value: 'ADMIN', label: 'Admin' },
];

export function LoginScreen() {
  const dispatch = useAppDispatch();
  const [role, setRole] = useState<StaffRole>('FRONT_DESK');
  const [password, setPassword] = useState('');
  const [staffLogin, { isLoading, isError, error }] = useStaffLoginMutation();
  // The login service answers 401 for a wrong password; anything else is a connection problem.
  const wrongPassword = isError && (error as { status?: number } | undefined)?.status === 401;

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    try {
      const result = await staffLogin({ role, password }).unwrap();
      dispatch(login({ role, token: result.token }));
    } catch {
      // isError is managed by RTK Query; nothing else to do here.
    }
  }

  return (
    <main className="mx-auto flex min-h-screen w-full max-w-md flex-col justify-center gap-6 bg-gray-50 px-6">
      <div>
        <p className="text-sm font-medium text-gray-500">Hotel Payment App</p>
        <h1 className="mt-1 text-3xl font-bold text-gray-900">Staff Sign In</h1>
      </div>

      {isError && (
        <div role="alert" className={alertError}>
          {wrongPassword
            ? 'Wrong password for that role. Check it and tap Sign In again.'
            : "Sign-in didn't work. Check your connection and tap Sign In again."}
        </div>
      )}

      <form onSubmit={handleSubmit} className="space-y-5">
        <fieldset className="space-y-3">
          <legend className={fieldLabel}>Choose your role</legend>
          {ROLES.map((r) => (
            <label
              key={r.value}
              className="flex min-h-12 cursor-pointer items-center gap-3 rounded-lg border border-gray-300 bg-white px-4 text-base text-gray-900 has-[:checked]:border-indigo-600 has-[:checked]:bg-indigo-50"
            >
              <input
                type="radio"
                name="role"
                value={r.value}
                checked={role === r.value}
                onChange={() => setRole(r.value)}
                className="h-5 w-5 accent-indigo-600"
              />
              {r.label}
            </label>
          ))}
        </fieldset>

        <div>
          <label htmlFor="staff-password" className={fieldLabel}>
            Password
          </label>
          <input
            id="staff-password"
            type="password"
            autoComplete="current-password"
            required
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            className={input}
          />
        </div>

        <button type="submit" disabled={isLoading} className={btnPrimary}>
          {isLoading ? 'Signing in…' : 'Sign In'}
        </button>
      </form>
    </main>
  );
}
