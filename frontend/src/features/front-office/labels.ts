/** Words for the codes the server sends. Display only: no rule or price lives here. */

const ROOM_TYPES: Record<string, string> = { STANDARD: 'Standard', DELUXE: 'Deluxe', SUITE: 'Suite' };
const VIEWS: Record<string, string> = { CITY: 'City view', GARDEN: 'Garden view', SUNNY: 'Sunny side' };
const BATHROOMS: Record<string, string> = {
  PRIVATE_SHOWER: 'Private bathroom with shower',
  PRIVATE_BATHTUB: 'Private bathroom with bathtub',
};
const AMENITIES: Record<string, string> = {
  WIFI: 'Wi-Fi',
  TV: 'TV',
  AIR_CONDITIONING: 'Air conditioning',
  MINIBAR: 'Minibar',
  DESK: 'Desk',
};

function titleCase(code: string): string {
  return code.charAt(0) + code.slice(1).toLowerCase().replace(/_/g, ' ');
}

export const roomTypeLabel = (code: string) => ROOM_TYPES[code] ?? titleCase(code);
export const viewLabel = (code: string) => VIEWS[code] ?? titleCase(code);
export const bathroomLabel = (code: string) => BATHROOMS[code] ?? titleCase(code);
export const amenityLabel = (code: string) => AMENITIES[code] ?? titleCase(code);

export function guestsLabel(max: number): string {
  return max === 1 ? 'Sleeps 1' : `Sleeps ${max}`;
}

/** "2026-12-01" as "Tue 1 Dec 2026", read as a calendar date so no timezone can shift it. */
export function formatStayDate(iso: string): string {
  const [y, m, d] = iso.split('-').map(Number);
  return new Date(y!, m! - 1, d).toLocaleDateString('en-GB', {
    weekday: 'short',
    day: 'numeric',
    month: 'short',
    year: 'numeric',
  });
}
