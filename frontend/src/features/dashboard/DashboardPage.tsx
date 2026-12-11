import { useState } from 'react';
import { CartesianGrid, Legend, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { alertError, btnPrimary, fieldLabel, input, sectionTitle, stateText } from '../../components/ui';
import { useGetDashboardQuery, type Dashboard } from './dashboardApi';

/** yyyy-mm-dd in local time: the default range is the last 30 days ending today. */
function isoDay(date: Date): string {
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return `${date.getFullYear()}-${month}-${day}`;
}

function defaultRange() {
  const to = new Date();
  const from = new Date(to);
  from.setDate(from.getDate() - 29);
  return { from: isoDay(from), to: isoDay(to) };
}

/** The server's own message for a rejected range (e.g. "The date range can be at most 366 days"). */
function serverMessage(error: unknown): string {
  const data = (error as { data?: { error?: unknown } } | undefined)?.data;
  if (data && typeof data.error === 'string' && data.error.length > 0) return data.error;
  return 'The dashboard could not be loaded. Please try again.';
}

const money = (amount: number, currency: string) =>
  new Intl.NumberFormat('en-US', { style: 'currency', currency }).format(amount);

/**
 * ADMIN-only dashboard. It sends the chosen dates and displays what comes back: every count, sum and net figure is
 * worked out by the backend, and nothing here adds or subtracts anything.
 */
export default function DashboardPage() {
  const initial = defaultRange();
  const [draft, setDraft] = useState(initial);
  const [range, setRange] = useState(initial);
  // currentData (not data): a new or rejected range must not leave the previous range's figures on screen.
  const { currentData: dashboard, isFetching, isError, error } = useGetDashboardQuery(range);

  return (
    <div className="mx-auto max-w-6xl space-y-6 p-4 sm:p-6">
      <h1 className="text-2xl font-bold text-gray-900">Dashboard</h1>

      <form
        aria-label="Date range"
        onSubmit={(e) => {
          e.preventDefault();
          setRange(draft);
        }}
        className="flex flex-wrap items-end gap-4 rounded-lg border border-gray-200 bg-white p-4"
      >
        <div>
          <label htmlFor="dashboard-from" className={fieldLabel}>From</label>
          <input
            id="dashboard-from"
            type="date"
            value={draft.from}
            onChange={(e) => setDraft((d) => ({ ...d, from: e.target.value }))}
            className={input}
          />
        </div>
        <div>
          <label htmlFor="dashboard-to" className={fieldLabel}>To</label>
          <input
            id="dashboard-to"
            type="date"
            value={draft.to}
            onChange={(e) => setDraft((d) => ({ ...d, to: e.target.value }))}
            className={input}
          />
        </div>
        <div className="w-full sm:w-48">
          <button type="submit" disabled={isFetching} className={btnPrimary}>
            {isFetching ? 'Loading…' : 'Show'}
          </button>
        </div>
      </form>

      {isError && (
        <p role="alert" className={alertError}>
          {serverMessage(error)}
        </p>
      )}

      {isFetching && !dashboard && !isError && <p className={stateText}>Loading the dashboard…</p>}

      {dashboard && !isError && <DashboardBody dashboard={dashboard} />}
    </div>
  );
}

function DashboardBody({ dashboard }: { dashboard: Dashboard }) {
  const c = dashboard.currency;
  const cards: { label: string; value: string }[] = [
    { label: 'Guests', value: String(dashboard.guestCount) },
    { label: 'Sales (checkouts)', value: String(dashboard.salesCount) },
    { label: 'Revenue excl. tax', value: money(dashboard.revenueExclTax, c) },
    { label: 'Tax collected', value: money(dashboard.taxCollected, c) },
    { label: 'Revenue incl. tax', value: money(dashboard.revenueInclTax, c) },
    { label: dashboard.expenditureLabel, value: money(dashboard.expenditure, c) },
    { label: 'Net sales', value: money(dashboard.netSales, c) },
  ];

  return (
    <div className="space-y-6">
      <p className={stateText}>
        {dashboard.from} to {dashboard.to}
      </p>

      <ul aria-label="Key figures" className="grid grid-cols-2 gap-4 lg:grid-cols-4">
        {cards.map((card) => (
          <li key={card.label} className="rounded-lg border border-gray-200 bg-white p-4">
            <p className="text-sm text-gray-600">{card.label}</p>
            <p className="mt-1 text-2xl font-semibold tabular-nums text-gray-900">{card.value}</p>
          </li>
        ))}
      </ul>

      <section aria-label="Daily revenue" className="rounded-lg border border-gray-200 bg-white p-4">
        <h2 className={sectionTitle}>Daily revenue</h2>
        <div role="img" aria-label="Line chart of daily revenue including and excluding tax" className="mt-3 h-72 w-full">
          <ResponsiveContainer width="100%" height="100%">
            <LineChart data={dashboard.daily} margin={{ top: 8, right: 16, bottom: 8, left: 8 }}>
              <CartesianGrid strokeDasharray="3 3" />
              <XAxis dataKey="date" tick={{ fontSize: 12 }} />
              <YAxis tick={{ fontSize: 12 }} width={64} />
              <Tooltip formatter={(value) => money(Number(value), c)} />
              <Legend />
              <Line type="monotone" dataKey="revenueInclTax" name="Revenue incl. tax" stroke="#4f46e5" strokeWidth={2} dot={false} />
              <Line type="monotone" dataKey="revenueExclTax" name="Revenue excl. tax" stroke="#0d9488" strokeWidth={2} dot={false} />
            </LineChart>
          </ResponsiveContainer>
        </div>
        <table className="sr-only">
          <caption>Daily revenue</caption>
          <thead>
            <tr>
              <th scope="col">Date</th>
              <th scope="col">Revenue excl. tax</th>
              <th scope="col">Revenue incl. tax</th>
            </tr>
          </thead>
          <tbody>
            {dashboard.daily.map((day) => (
              <tr key={day.date}>
                <th scope="row">{day.date}</th>
                <td>{money(day.revenueExclTax, c)}</td>
                <td>{money(day.revenueInclTax, c)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>
    </div>
  );
}
