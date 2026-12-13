import { createApi, fetchBaseQuery } from '@reduxjs/toolkit/query/react';
import type {
  AvailabilityResponse,
  EstimateResponse,
  OnlineBookingConfirmation,
  OnlineBookingRequest,
} from '../features/front-office/types';

export interface AvailabilityArgs {
  checkIn: string;
  checkOut: string;
  roomType?: string;
  view?: string;
  guests?: number | null;
  maxPrice?: number | null;
}

export interface EstimateArgs {
  roomId: string;
  checkIn: string;
  checkOut: string;
}

/**
 * The guest-facing API (front office, layer 2d). Deliberately sends NO staff token.
 * The gateway checks any Bearer header even on a public route, so a stale staff token
 * left in this browser would make a guest's request fail with 401.
 */
export const publicApi = createApi({
  reducerPath: 'publicApi',
  baseQuery: fetchBaseQuery({
    baseUrl: import.meta.env['VITE_API_BASE_URL'] as string,
  }),
  endpoints: (build) => ({
    getAvailability: build.query<AvailabilityResponse, AvailabilityArgs>({
      query: ({ checkIn, checkOut, roomType, view, guests, maxPrice }) => ({
        url: '/api/v1/public/availability',
        // Only the filters the guest actually set are sent; the server does the filtering.
        params: {
          checkIn,
          checkOut,
          ...(roomType ? { roomType } : {}),
          ...(view ? { view } : {}),
          ...(guests ? { guests } : {}),
          ...(maxPrice ? { maxPrice } : {}),
        },
      }),
    }),
    getEstimate: build.query<EstimateResponse, EstimateArgs>({
      query: ({ roomId, checkIn, checkOut }) => ({
        url: '/api/v1/public/estimate',
        params: { roomId, checkIn, checkOut },
      }),
    }),
    createOnlineBooking: build.mutation<OnlineBookingConfirmation, OnlineBookingRequest>({
      query: (body) => ({
        url: '/api/v1/public/bookings',
        method: 'POST',
        body,
      }),
    }),
  }),
});

export const { useGetAvailabilityQuery, useGetEstimateQuery, useCreateOnlineBookingMutation } = publicApi;
