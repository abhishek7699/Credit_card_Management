import type { AvailabilityResponse, BillEstimate, OfferRoom, RoomFacets } from './types';

/** Test data in the shape the server sends. */
export function makeRoom(overrides: Partial<OfferRoom> = {}): OfferRoom {
  return {
    roomId: 'room-101',
    roomNumber: '101',
    roomType: 'STANDARD',
    nightlyRate: 129,
    total: 258,
    included: ['Wi-Fi'],
    description: 'A calm, well-lit room. Its windows look out over the quiet garden.',
    bedType: 'Queen bed',
    sizeSqm: 24,
    maxGuests: 2,
    floor: 1,
    view: 'GARDEN',
    bathroom: 'PRIVATE_SHOWER',
    amenities: ['WIFI', 'TV', 'AIR_CONDITIONING'],
    breakfastIncluded: false,
    photos: [
      { url: '/rooms/room-standard-garden-single.svg', alt: 'Room 101, queen bed' },
      { url: '/rooms/bathroom-shower.svg', alt: 'Private bathroom of room 101' },
      { url: '/rooms/view-garden.svg', alt: 'The garden view from room 101' },
    ],
    ...overrides,
  };
}

export function makeFacets(overrides: Partial<RoomFacets> = {}): RoomFacets {
  return {
    roomTypes: ['DELUXE', 'STANDARD'],
    views: ['CITY', 'GARDEN'],
    maxGuests: 4,
    minNightlyRate: 129,
    maxNightlyRate: 249,
    ...overrides,
  };
}

export function makeAvailability(rooms: OfferRoom[], overrides: Partial<AvailabilityResponse> = {}): AvailabilityResponse {
  return {
    checkIn: '2030-01-10',
    checkOut: '2030-01-12',
    nights: 2,
    rooms,
    totalAvailable: rooms.length,
    facets: makeFacets(),
    ...overrides,
  };
}

/** An estimate as the server returns it for room 101-style pricing (129.00 x 2 nights): the figures are the
 *  server's, copied here, never computed by the app. */
export function makeEstimate(overrides: Partial<BillEstimate> = {}): BillEstimate {
  return {
    currency: 'USD',
    lines: [
      { costCode: 'ROOM', description: 'Room charge', amount: 258, tax: false },
      { costCode: 'SVC', description: 'Service fee', amount: 5.16, tax: false },
      { costCode: 'TAX_SALES', description: 'Sales tax', amount: 15.79, tax: true },
      { costCode: 'TAX_OCC', description: 'Occupancy tax', amount: 15.48, tax: true },
    ],
    subtotal: 263.16,
    totalTax: 31.27,
    estimatedTotal: 294.43,
    ...overrides,
  };
}
