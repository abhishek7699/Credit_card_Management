export type StaffRole = 'FRONT_DESK' | 'HOUSEKEEPING' | 'ADMIN';

export type RoomStatus = 'VACANT_CLEAN' | 'OCCUPIED' | 'DIRTY' | 'MAINTENANCE';

export interface RoomBoardEntry {
  roomId: string;
  roomNumber: string;
  position: number;
  status: RoomStatus;
  guestName: string | null;
  checkIn: string | null;
  checkOut: string | null;
  currentBookingId: string | null;
  arrivingBookingId: string | null;
  arrivingGuestName: string | null;
  /** null when the room has no current occupant (not CHECKED_IN) — only ever
   *  true/false for an occupied room (US2). */
  hasBalanceDue: boolean | null;
  /** Where the occupant's booking came from; null when the room has no occupant. */
  bookingSource?: BookingSource | null;
  /** Where the arriving-today booking came from; null when nothing is arriving. */
  arrivingBookingSource?: BookingSource | null;
}

/** STAFF: created by front-desk staff. ONLINE: made by the guest (front office). */
export type BookingSource = 'STAFF' | 'ONLINE';

export interface RoomBoardFloor {
  floor: number;
  rooms: RoomBoardEntry[];
}

// CONFIRMED is reached synchronously on creation now (2026-10-31 rework) -- 'HELD'
// no longer exists. 'CANCELLED' is kept: unreachable through this layer's own flow
// today, but a valid status layer 2f's planned staff-cancellation feature will reach.
export type BookingStatus =
  | 'CONFIRMED'
  | 'CANCELLED'
  | 'CHECKED_IN'
  | 'CHECKOUT_PENDING'
  | 'CHECKED_OUT';

export type ChargeType = 'ROOM_SERVICE' | 'MINIBAR' | 'LAUNDRY' | 'OTHER';

export interface Charge {
  chargeId: string;
  type: ChargeType;
  description: string;
  amount: number;
  createdAt: string;
}

/** Guest-detail fields recorded at booking (FR-017/FR-018) -- visible on a
 *  booking's own detail both before and after check-in (FR-023). */
export interface GuestDetails {
  firstName: string;
  lastName: string;
  /** Last 4 of the guest's government ID and date of birth. The backend sends them only to front
   *  desk and admin (and not at all for bookings made before they were collected); absent otherwise. */
  govIdLast4?: string | null;
  dateOfBirth?: string | null;
  guestPhone: string;
  guestEmail: string | null;
  visitingFrom: string | null;
  adults: number;
  children: number;
  expectedArrivalTime: string | null;
  expectedDepartureTime: string | null;
  notes: string | null;
}

export interface Booking extends GuestDetails {
  bookingId: string;
  roomId: string;
  checkIn: string;
  checkOut: string;
  status: BookingStatus;
  cancellationReason: string | null;
  charges: Charge[];
  balanceDue: number;
}

/** One line of a checkout bill. {@code tax} marks the tax lines. Amounts are decimal numbers worked out by the backend. */
export interface BillLine {
  costCode: string;
  description: string;
  amount: number;
  tax: boolean;
}

/** The checkout bill exactly as the backend returns it: the frontend only displays these numbers. */
export interface Bill {
  bookingId: string;
  currency: string;
  lines: BillLine[];
  subtotal: number;
  totalTax: number;
  grandTotal: number;
  balanceDue: number;
}

export interface CardDetails {
  cardNumber: string;
  expiry: string;
  cvv: string;
  cardholderName: string;
}

/** Submitted straight to the API — no card, of any kind, at this step (FR-017).
 *  firstName/lastName/govIdLast4/dateOfBirth/guestPhone/checkIn/checkOut are required; every other field is
 *  optional (FR-018) and simply omitted from the request body when blank. */
export interface BookingFormValues {
  roomId: string;
  firstName: string;
  lastName: string;
  govIdLast4: string;
  dateOfBirth: string;
  guestPhone: string;
  checkIn: string;
  checkOut: string;
  guestEmail?: string;
  visitingFrom?: string;
  adults?: number;
  children?: number;
  expectedArrivalTime?: string;
  expectedDepartureTime?: string;
  notes?: string;
}
