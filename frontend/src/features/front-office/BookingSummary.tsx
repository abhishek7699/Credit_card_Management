import { formatMoney, nightsLabel } from './format';
import { formatStayDate, roomTypeLabel } from './labels';
import { Icon } from './icons';
import type { OfferRoom } from './types';

interface BookingSummaryProps {
  room: OfferRoom;
  checkIn: string;
  checkOut: string;
  nights: number;
  onChangeRoom: () => void;
}

/** The price breakdown for the chosen room. Every number is the server's: nightly rate, and the total it computed. */
export function BookingSummary({ room, checkIn, checkOut, nights, onChangeRoom }: BookingSummaryProps) {
  const photo = room.photos[0];
  return (
    <aside aria-label="Booking summary" className="overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-sm">
      {photo && <img src={photo.url} alt="" className="h-32 w-full object-cover" />}
      <div className="space-y-4 p-4">
        <div>
          <h2 className="text-lg font-semibold text-slate-900">
            Room {room.roomNumber} · {roomTypeLabel(room.roomType)}
          </h2>
          <p className="text-sm text-slate-700">{room.bedType}</p>
        </div>
        <dl className="space-y-1 text-sm">
          <div className="flex justify-between gap-2">
            <dt className="text-slate-700">Check-in</dt>
            <dd className="font-medium">{formatStayDate(checkIn)}</dd>
          </div>
          <div className="flex justify-between gap-2">
            <dt className="text-slate-700">Check-out</dt>
            <dd className="font-medium">{formatStayDate(checkOut)}</dd>
          </div>
          <div className="flex justify-between gap-2">
            <dt className="text-slate-700">Stay</dt>
            <dd className="font-medium">{nightsLabel(nights)}</dd>
          </div>
          <div className="flex justify-between gap-2">
            <dt className="text-slate-700">Rate</dt>
            <dd className="font-medium">{formatMoney(room.nightlyRate)} per night</dd>
          </div>
          <div className="flex justify-between gap-2 border-t border-slate-200 pt-2 text-base">
            <dt className="font-semibold">Total</dt>
            <dd data-testid="summary-total" className="font-bold">
              {formatMoney(room.total)}
            </dd>
          </div>
        </dl>
        <ul className="space-y-2 rounded-lg bg-slate-50 p-3 text-sm text-slate-800">
          <li className="flex gap-2">
            <Icon name="CARD" className="mt-0.5 h-4 w-4 shrink-0 text-emerald-700" />
            Pay at checkout. Nothing is charged now.
          </li>
          <li className="flex gap-2">
            <Icon name="LOCK" className="mt-0.5 h-4 w-4 shrink-0 text-emerald-700" />
            We only check your card is valid. We never store the number or security code.
          </li>
          <li className="flex gap-2">
            <Icon name="CLOCK" className="mt-0.5 h-4 w-4 shrink-0 text-emerald-700" />
            Confirmed instantly, with a booking reference.
          </li>
        </ul>
        <button
          type="button"
          onClick={onChangeRoom}
          className="min-h-11 w-full rounded-lg border border-slate-300 px-4 py-2 text-sm font-medium text-slate-800 hover:bg-slate-50 focus-visible:outline focus-visible:outline-2 focus-visible:outline-indigo-600"
        >
          Choose a different room
        </button>
      </div>
    </aside>
  );
}
