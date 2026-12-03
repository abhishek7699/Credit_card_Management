import type { RoomFilters } from './types';

export const NO_FILTERS: RoomFilters = { roomType: '', view: '', guests: null, maxPrice: null };

export function hasFilters(f: RoomFilters): boolean {
  return Boolean(f.roomType || f.view || f.guests || f.maxPrice);
}
