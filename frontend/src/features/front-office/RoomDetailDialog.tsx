import { useEffect, useRef, type KeyboardEvent } from 'react';
import { formatMoney, nightsLabel } from './format';
import { roomTypeLabel } from './labels';
import { PhotoGallery } from './PhotoGallery';
import { AmenityList, KeyFacts } from './RoomFacts';
import type { OfferRoom } from './types';

interface RoomDetailDialogProps {
  room: OfferRoom;
  nights: number;
  onClose: () => void;
  onBook: (room: OfferRoom) => void;
}

const FOCUSABLE = 'button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])';

/** The full view of one room: gallery, description, every fact and amenity, and the price. A modal dialog:
 *  Escape closes it, Tab stays inside it, and focus returns to the button that opened it. */
export function RoomDetailDialog({ room, nights, onClose, onBook }: RoomDetailDialogProps) {
  const dialogRef = useRef<HTMLDivElement>(null);
  const closeRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    const opener = document.activeElement as HTMLElement | null;
    closeRef.current?.focus();
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => {
      document.body.style.overflow = previousOverflow;
      opener?.focus?.();
    };
  }, []);

  function onKeyDown(event: KeyboardEvent) {
    if (event.key === 'Escape') {
      onClose();
      return;
    }
    if (event.key !== 'Tab') return;
    const items = Array.from(dialogRef.current?.querySelectorAll<HTMLElement>(FOCUSABLE) ?? []);
    const first = items[0];
    const last = items[items.length - 1];
    if (!first || !last) return;
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus();
    }
  }

  return (
    <div className="fixed inset-0 z-50 flex items-end justify-center bg-slate-900/60 sm:items-center sm:p-4" onKeyDown={onKeyDown}>
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby="room-detail-title"
        className="max-h-[92vh] w-full max-w-3xl overflow-y-auto rounded-t-2xl bg-white p-4 shadow-xl sm:rounded-2xl sm:p-6"
      >
        <div className="flex items-start justify-between gap-4">
          <div>
            <h2 id="room-detail-title" className="text-2xl font-bold text-slate-900">
              Room {room.roomNumber}
            </h2>
            <p className="text-sm text-slate-700">{roomTypeLabel(room.roomType)}</p>
          </div>
          <button
            ref={closeRef}
            type="button"
            onClick={onClose}
            aria-label="Close room details"
            className="flex h-11 w-11 items-center justify-center rounded-full border border-slate-300 text-xl text-slate-800 hover:bg-slate-50 focus-visible:outline focus-visible:outline-2 focus-visible:outline-indigo-600"
          >
            <span aria-hidden="true">×</span>
          </button>
        </div>

        <div className="mt-4 grid gap-6 md:grid-cols-2">
          <PhotoGallery photos={room.photos} />
          <div className="space-y-4">
            <p className="text-slate-800">{room.description}</p>
            <KeyFacts room={room} withDetails />
            <AmenityList room={room} />
          </div>
        </div>

        <div className="mt-6 flex flex-wrap items-center justify-between gap-3 border-t border-slate-200 pt-4">
          <div>
            <p>
              <span className="text-2xl font-bold">{formatMoney(room.nightlyRate)}</span>
              <span className="text-slate-700"> per night</span>
            </p>
            <p className="text-sm text-slate-700">
              Total for {nightsLabel(nights)}: <span className="font-semibold">{formatMoney(room.total)}</span>
            </p>
          </div>
          <button
            type="button"
            onClick={() => onBook(room)}
            className="min-h-11 rounded-lg bg-indigo-700 px-6 py-2 font-semibold text-white hover:bg-indigo-800 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
          >
            Book this room
          </button>
        </div>
      </div>
    </div>
  );
}
