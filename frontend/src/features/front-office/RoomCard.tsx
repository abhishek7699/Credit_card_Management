import { formatMoney, nightsLabel } from './format';
import { roomTypeLabel } from './labels';
import { AmenityList, KeyFacts } from './RoomFacts';
import type { OfferRoom } from './types';

interface RoomCardProps {
  room: OfferRoom;
  nights: number;
  onSelect: (room: OfferRoom) => void;
  onDetails: (room: OfferRoom) => void;
}

/** One free room: photo, key facts, amenity icons, the nightly rate and the stay total (both from the server). */
export function RoomCard({ room, nights, onSelect, onDetails }: RoomCardProps) {
  const photo = room.photos[0];
  return (
    <li
      data-testid={`offer-${room.roomNumber}`}
      className="overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-sm transition hover:shadow-md md:flex"
    >
      <div className="relative bg-slate-200 md:w-2/5">
        {photo && (
          <img src={photo.url} alt={photo.alt} loading="lazy" className="h-52 w-full object-cover md:h-full md:min-h-64" />
        )}
        <span className="absolute left-3 top-3 rounded-full bg-slate-900/85 px-3 py-1 text-xs font-semibold uppercase tracking-wide text-white">
          {roomTypeLabel(room.roomType)}
        </span>
      </div>
      <div className="flex flex-1 flex-col gap-3 p-4 sm:p-5">
        <div>
          <h3 className="text-xl font-semibold text-slate-900">Room {room.roomNumber}</h3>
          <p className="mt-1 text-sm text-slate-700">{room.description}</p>
        </div>
        <KeyFacts room={room} />
        <AmenityList room={room} />
        <div className="mt-auto flex flex-wrap items-end justify-between gap-3 border-t border-slate-100 pt-3">
          <div>
            <p>
              <span className="text-2xl font-bold text-slate-900">{formatMoney(room.nightlyRate)}</span>
              <span className="text-sm text-slate-700"> per night</span>
            </p>
            <p className="text-sm text-slate-700">
              Total for {nightsLabel(nights)}: <span className="font-semibold">{formatMoney(room.total)}</span>
            </p>
          </div>
          <div className="flex flex-wrap gap-2">
            <button
              type="button"
              onClick={() => onDetails(room)}
              aria-label={`View details for room ${room.roomNumber}`}
              className="min-h-11 rounded-lg border border-slate-300 bg-white px-4 py-2 font-medium text-slate-800 hover:bg-slate-50 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
            >
              View details
            </button>
            <button
              type="button"
              onClick={() => onSelect(room)}
              className="min-h-11 rounded-lg bg-indigo-700 px-5 py-2 font-semibold text-white hover:bg-indigo-800 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
            >
              Book room {room.roomNumber}
            </button>
          </div>
        </div>
      </div>
    </li>
  );
}
