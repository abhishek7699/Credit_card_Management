import { lazy, Suspense, type ReactNode } from 'react';
import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom';
import { ErrorBoundary } from './components/ErrorBoundary';
import { LoadingSpinner } from './components/LoadingSpinner';
import { StaffShell } from './components/StaffShell';
import { StaffAuthGate } from './features/staff-session/StaffAuthGate';
import { useAppSelector } from './store';

const RoomBoard = lazy(() => import('./features/room-board/RoomBoard'));
const Dashboard = lazy(() => import('./features/dashboard/DashboardPage'));
const FrontOffice = lazy(() => import('./features/front-office/FrontOffice'));
const BookingConfirmation = lazy(() => import('./features/front-office/BookingConfirmation'));

/** The dashboard is for ADMIN only. Anyone else who opens its address is sent back to the room board
 *  (the backend refuses them as well: the gateway answers 403). */
function AdminOnly({ children }: { children: ReactNode }) {
  const role = useAppSelector((s) => s.staffSession.role);
  return role === 'ADMIN' ? <>{children}</> : <Navigate to="/staff" replace />;
}

function StaffApp() {
  return (
    <StaffAuthGate>
      <StaffShell>
        <Suspense fallback={<LoadingSpinner />}>
          <Routes>
            <Route index element={<RoomBoard />} />
            <Route
              path="dashboard"
              element={
                <AdminOnly>
                  <Dashboard />
                </AdminOnly>
              }
            />
            <Route path="*" element={<Navigate to="/staff" replace />} />
          </Routes>
        </Suspense>
      </StaffShell>
    </StaffAuthGate>
  );
}

export default function App() {
  return (
    <BrowserRouter>
      <ErrorBoundary>
        <Routes>
          {/* Guest front office (public, no login) at /. */}
          <Route
            path="/"
            element={
              <Suspense fallback={<LoadingSpinner />}>
                <FrontOffice />
              </Suspense>
            }
          />
          <Route
            path="/booked/:bookingId"
            element={
              <Suspense fallback={<LoadingSpinner />}>
                <BookingConfirmation />
              </Suspense>
            }
          />
          {/* Staff app, unchanged, at /staff. */}
          <Route path="/staff/*" element={<StaffApp />} />
          {/* Any other path goes back to the front office. */}
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </ErrorBoundary>
    </BrowserRouter>
  );
}
