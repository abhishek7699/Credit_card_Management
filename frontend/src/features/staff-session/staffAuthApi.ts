import { api } from '../../store/api';
import type { StaffRole } from '../../types/staff';

interface LoginResponse {
  token: string;
}

export interface StaffCredentials {
  role: StaffRole;
  password: string;
}

export const staffAuthApi = api.injectEndpoints({
  endpoints: (build) => ({
    staffLogin: build.mutation<LoginResponse, StaffCredentials>({
      query: ({ role, password }) => ({ url: '/dev/login', method: 'POST', body: { role, password } }),
    }),
  }),
});

export const { useStaffLoginMutation } = staffAuthApi;
