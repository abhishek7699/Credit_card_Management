import { Icon } from './icons';
import { amenityLabel, bathroomLabel, guestsLabel, viewLabel } from './labels';
import type { OfferRoom } from './types';

/** Key facts (bed, size, guests, view) as an icon list. Shared by the card and the detail view. */
export function KeyFacts({ room, withDetails = false }: { room: OfferRoom; withDetails?: boolean }) {
  const facts: { icon: string; text: string }[] = [
    { icon: 'BED', text: room.bedType },
    { icon: 'SIZE', text: `${room.sizeSqm} m²` },
    { icon: 'GUESTS', text: guestsLabel(room.maxGuests) },
    { icon: 'VIEW', text: viewLabel(room.view) },
  ];
  if (withDetails) {
    facts.push({ icon: 'FLOOR', text: `Floor ${room.floor}` }, { icon: 'BATH', text: bathroomLabel(room.bathroom) });
  }
  return (
    <ul aria-label={`Key facts for room ${room.roomNumber}`} className="grid grid-cols-2 gap-x-4 gap-y-1.5 text-sm text-slate-700">
      {facts.map((f) => (
        <li key={f.icon} className="flex items-center gap-2">
          <Icon name={f.icon} className="h-4 w-4 shrink-0 text-indigo-700" />
          {f.text}
        </li>
      ))}
    </ul>
  );
}

/** Amenities with icons, plus whether breakfast is included. */
export function AmenityList({ room }: { room: OfferRoom }) {
  return (
    <ul aria-label={`Amenities in room ${room.roomNumber}`} className="flex flex-wrap gap-2 text-sm">
      {room.amenities.map((a) => (
        <li key={a} className="flex items-center gap-1.5 rounded-full bg-slate-100 px-2.5 py-1 text-slate-800">
          <Icon name={a} className="h-4 w-4" />
          {amenityLabel(a)}
        </li>
      ))}
      <li
        className={
          room.breakfastIncluded
            ? 'flex items-center gap-1.5 rounded-full bg-emerald-100 px-2.5 py-1 font-medium text-emerald-900'
            : 'flex items-center gap-1.5 rounded-full bg-slate-100 px-2.5 py-1 text-slate-700'
        }
      >
        <Icon name="BREAKFAST" className="h-4 w-4" />
        {room.breakfastIncluded ? 'Breakfast included' : 'Breakfast not included'}
      </li>
    </ul>
  );
}
