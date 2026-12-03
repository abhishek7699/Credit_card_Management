import { formatMoney } from './format';
import { roomTypeLabel, viewLabel } from './labels';
import { NO_FILTERS, hasFilters } from './filters';
import type { RoomFacets, RoomFilters } from './types';

interface FilterBarProps {
  facets: RoomFacets;
  filters: RoomFilters;
  onChange: (filters: RoomFilters) => void;
}

const selectClass =
  'mt-1 min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-slate-900 focus-visible:outline focus-visible:outline-2 focus-visible:outline-indigo-600';

/** Room type, view, guests and price filters. The options come from the server (facets) and the server
 *  does the filtering; this only collects the guest's choices. */
export function FilterBar({ facets, filters, onChange }: FilterBarProps) {
  const guestOptions = Array.from({ length: facets.maxGuests }, (_, i) => i + 1);
  const priceCeiling = filters.maxPrice ?? facets.maxNightlyRate;
  const priceFilterUseful = facets.maxNightlyRate > facets.minNightlyRate;

  return (
    <form aria-label="Filter rooms" onSubmit={(e) => e.preventDefault()} className="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm">
      <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <label className="text-sm font-medium text-slate-800">
          Room type
          <select className={selectClass} value={filters.roomType} onChange={(e) => onChange({ ...filters, roomType: e.target.value })}>
            <option value="">Any type</option>
            {facets.roomTypes.map((t) => (
              <option key={t} value={t}>
                {roomTypeLabel(t)}
              </option>
            ))}
          </select>
        </label>
        <label className="text-sm font-medium text-slate-800">
          View
          <select className={selectClass} value={filters.view} onChange={(e) => onChange({ ...filters, view: e.target.value })}>
            <option value="">Any view</option>
            {facets.views.map((v) => (
              <option key={v} value={v}>
                {viewLabel(v)}
              </option>
            ))}
          </select>
        </label>
        <label className="text-sm font-medium text-slate-800">
          Guests
          <select
            className={selectClass}
            value={filters.guests ?? ''}
            onChange={(e) => onChange({ ...filters, guests: e.target.value ? Number(e.target.value) : null })}
          >
            <option value="">Any number</option>
            {guestOptions.map((n) => (
              <option key={n} value={n}>
                {n === 1 ? '1 guest' : `${n} guests`}
              </option>
            ))}
          </select>
        </label>
        {priceFilterUseful && (
          <label className="text-sm font-medium text-slate-800">
            Max price per night: <span className="font-semibold">{formatMoney(priceCeiling)}</span>
            <input
              type="range"
              aria-label="Max price per night"
              min={facets.minNightlyRate}
              max={facets.maxNightlyRate}
              step={10}
              value={priceCeiling}
              onChange={(e) => {
                const value = Number(e.target.value);
                onChange({ ...filters, maxPrice: value >= facets.maxNightlyRate ? null : value });
              }}
              className="mt-3 w-full accent-indigo-700"
            />
          </label>
        )}
      </div>
      {hasFilters(filters) && (
        <button
          type="button"
          onClick={() => onChange(NO_FILTERS)}
          className="mt-3 min-h-11 rounded-lg px-3 text-sm font-medium text-indigo-800 underline hover:bg-indigo-50 focus-visible:outline focus-visible:outline-2 focus-visible:outline-indigo-600"
        >
          Clear filters
        </button>
      )}
    </form>
  );
}
