import { nightsLabel } from './format';
import { RoomCard } from './RoomCard';
import type { OfferRoom } from './types';

interface AvailableRoomsProps {
  rooms: OfferRoom[];
  nights: number;
  /** Rooms free before the filters were applied. */
  totalAvailable: number;
  filtered: boolean;
  onSelect: (room: OfferRoom) => void;
  onDetails: (room: OfferRoom) => void;
  onClearFilters: () => void;
}

/** The room cards, or the right message when there are none: nothing free for the dates, or nothing that
 *  matches the filters. */
export function AvailableRooms({ rooms, nights, totalAvailable, filtered, onSelect, onDetails, onClearFilters }: AvailableRoomsProps) {
  if (totalAvailable === 0) {
    return (
      <p className="rounded-2xl border border-slate-200 bg-white p-6 text-slate-800">
        No rooms are free for those dates. Try different dates.
      </p>
    );
  }
  if (rooms.length === 0) {
    return (
      <div className="rounded-2xl border border-slate-200 bg-white p-6 text-slate-800">
        <p>No rooms match your filters.</p>
        {filtered && (
          <button
            type="button"
            onClick={onClearFilters}
            className="mt-3 min-h-11 rounded-lg bg-indigo-700 px-4 py-2 font-medium text-white hover:bg-indigo-800 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
          >
            Clear filters
          </button>
        )}
      </div>
    );
  }
  return (
    <section aria-label="Available rooms" className="space-y-4">
      <h2 className="text-2xl font-bold text-slate-900">Available rooms</h2>
      <p role="status" className="text-slate-700">
        {rooms.length === 1 ? '1 room' : `${rooms.length} rooms`} for {nightsLabel(nights)}
      </p>
      <ul className="space-y-4">
        {rooms.map((room) => (
          <RoomCard key={room.roomId} room={room} nights={nights} onSelect={onSelect} onDetails={onDetails} />
        ))}
      </ul>
    </section>
  );
}
