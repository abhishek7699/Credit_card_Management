import { api } from '../../store/api';

/** One day of the dashboard. Every figure is worked out by the backend. */
export interface DashboardDay {
  date: string;
  guestCount: number;
  salesCount: number;
  revenueExclTax: number;
  taxCollected: number;
  revenueInclTax: number;
  expenditure: number;
  netSales: number;
}

export interface Dashboard {
  from: string;
  to: string;
  currency: string;
  /** What "expenditure" is called on screen; the server says, so the label can change without a frontend change. */
  expenditureLabel: string;
  guestCount: number;
  salesCount: number;
  revenueExclTax: number;
  taxCollected: number;
  revenueInclTax: number;
  expenditure: number;
  netSales: number;
  daily: DashboardDay[];
}

export interface DashboardRange {
  from: string;
  to: string;
}

export const dashboardApi = api.injectEndpoints({
  endpoints: (build) => ({
    getDashboard: build.query<Dashboard, DashboardRange>({
      query: ({ from, to }) => `/api/v1/reports/dashboard?from=${from}&to=${to}`,
    }),
  }),
});

export const { useGetDashboardQuery } = dashboardApi;
