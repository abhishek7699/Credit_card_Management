/** Shapes of the guest-facing API (booking-service PublicBookingController). The server
 *  decides every price and rule; these types only describe what is displayed. */

export interface RoomPhoto {
  url: string;
  alt: string;
}

/** One free room with everything the guest sees. `view`, `bathroom` and `amenities` are codes from
 *  the server (GARDEN, PRIVATE_BATHTUB, WIFI, ...); labels.ts turns them into words. */
export interface OfferRoom {
  roomId: string;
  roomNumber: string;
  roomType: string;
  nightlyRate: number;
  total: number;
  included: string[];
  description: string;
  bedType: string;
  sizeSqm: number;
  maxGuests: number;
  floor: number;
  view: string;
  bathroom: string;
  amenities: string[];
  breakfastIncluded: boolean;
  photos: RoomPhoto[];
}

/** What the guest can filter by, from every room free for the dates (before any filter). */
export interface RoomFacets {
  roomTypes: string[];
  views: string[];
  maxGuests: number;
  minNightlyRate: number;
  maxNightlyRate: number;
}

export interface AvailabilityResponse {
  checkIn: string;
  checkOut: string;
  nights: number;
  rooms: OfferRoom[];
  /** Rooms free before the filters; 0 means nothing is free, not just "nothing matches". */
  totalAvailable: number;
  facets: RoomFacets;
}

/** Filters sent to the server, which does the filtering. Empty/null means "any". */
export interface RoomFilters {
  roomType: string;
  view: string;
  guests: number | null;
  maxPrice: number | null;
}

/** The guest's card. Sent once so the server can check it with no charge; the server keeps only the
 *  outcome and the last 4 digits, and this app never stores it. */
export interface GuestCard {
  cardNumber: string;
  expiry: string;
  cvv: string;
  cardholderName: string;
}

export interface OnlineBookingRequest {
  roomId: string;
  checkIn: string;
  checkOut: string;
  firstName: string;
  lastName: string;
  govIdLast4: string;
  dateOfBirth: string;
  guestPhone: string;
  guestEmail: string | null;
  adults: number;
  children: number;
  card: GuestCard;
}

/** One line of the estimated bill, exactly as the server worked it out: cost code, description, amount. */
export interface EstimateLine {
  costCode: string;
  description: string;
  amount: number;
  tax: boolean;
}

/** The server's estimate of what checkout will charge for the room (extras are added at checkout).
 *  The same calculation as the checkout bill; nothing here is added up by the app. */
export interface BillEstimate {
  currency: string;
  lines: EstimateLine[];
  subtotal: number;
  totalTax: number;
  estimatedTotal: number;
}

export interface EstimateResponse {
  roomId: string;
  roomNumber: string;
  roomType: string;
  checkIn: string;
  checkOut: string;
  nights: number;
  estimate: BillEstimate;
}

export interface OnlineBookingConfirmation {
  bookingId: string;
  status: string;
  roomNumber: string;
  roomType: string;
  checkIn: string;
  checkOut: string;
  nights: number;
  total: number;
  payAtCheckout: boolean;
  estimate: BillEstimate;
}
