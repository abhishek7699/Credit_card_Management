import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { skipToken } from '@reduxjs/toolkit/query';
import { useCreateOnlineBookingMutation, useGetAvailabilityQuery, useGetEstimateQuery } from '../../store/publicApi';
import { AvailableRooms } from './AvailableRooms';
import { BookingSummary } from './BookingSummary';
import { FilterBar } from './FilterBar';
import { NO_FILTERS, hasFilters } from './filters';
import { GuestBookingForm, type GuestDetails } from './GuestBookingForm';
import { RoomDetailDialog } from './RoomDetailDialog';
import { SearchHero, type Dates } from './SearchHero';
import { errorMessage } from '../../components/apiError';
import { fieldErrors } from '../../components/fieldErrors';
import { greetingFor } from './greeting';
import { localIsoDate } from './format';
import type { OfferRoom, RoomFilters } from './types';

/** The guest's front page at /: a greeting for their local time, a date search, filters, the rooms free for
 *  those dates, a room detail view, and the booking form beside a price summary. Every price and rule
 *  comes from the server; this page only displays and submits. */
export default function FrontOffice() {
  const navigate = useNavigate();
  const greeting = useMemo(() => greetingFor(new Date().getHours()), []);
  const today = useMemo(() => localIsoDate(new Date()), []);

  const [draft, setDraft] = useState<Dates>({ checkIn: '', checkOut: '' });
  const [searched, setSearched] = useState<Dates | null>(null);
  const [dateError, setDateError] = useState<string | null>(null);
  const [filters, setFilters] = useState<RoomFilters>(NO_FILTERS);
  const [selected, setSelected] = useState<OfferRoom | null>(null);
  const [detail, setDetail] = useState<OfferRoom | null>(null);

  const availability = useGetAvailabilityQuery(searched ? { ...searched, ...filters } : skipToken);
  // The itemized estimate for the chosen room and dates, worked out by the server (same calculation as checkout).
  const estimate = useGetEstimateQuery(
    selected && searched ? { roomId: selected.roomId, ...searched } : skipToken,
  );
  const [createBooking, booking] = useCreateOnlineBookingMutation();

  // `data` keeps the last *successful* search after a failed one, so it would show rooms priced for
  // other dates. `currentData` is only ever the answer to what was asked for just now.
  const offers = availability.currentData;
  // The filter controls keep the last good facets while a filtered search reloads, so they do not vanish.
  const facets = availability.data?.facets;
  const formRef = useRef<HTMLDivElement>(null);

  // The form sits below the room list; bring it into view so a click visibly does something.
  useEffect(() => {
    if (!selected) return;
    formRef.current?.scrollIntoView?.({ behavior: 'smooth', block: 'start' });
    formRef.current?.querySelector('input')?.focus({ preventScroll: true });
  }, [selected]);

  function handleSearch(event: FormEvent) {
    event.preventDefault();
    if (!draft.checkIn || !draft.checkOut) {
      setDateError('Choose a check-in and a check-out date.');
      return;
    }
    if (draft.checkOut <= draft.checkIn) {
      setDateError('Check-out must be after check-in.');
      return;
    }
    setDateError(null);
    setSelected(null);
    setDetail(null);
    setFilters(NO_FILTERS);
    setSearched(draft);
  }

  function chooseRoom(room: OfferRoom) {
    setDetail(null);
    setSelected(room);
  }

  async function handleBook(details: GuestDetails) {
    if (!selected || !searched) return;
    try {
      const confirmation = await createBooking({
        roomId: selected.roomId,
        checkIn: searched.checkIn,
        checkOut: searched.checkOut,
        ...details,
      }).unwrap();
      navigate(`/booked/${confirmation.bookingId}`, { state: confirmation });
    } catch {
      // Shown below the form from booking.error; the guest stays on the page to retry.
    }
  }

  const searchError = dateError ?? (availability.error ? errorMessage(availability.error) : null);
  const loading = Boolean(searched) && availability.isFetching && !offers;

  return (
    <div className="min-h-screen bg-slate-50 text-slate-900">
      <SearchHero
        greeting={greeting}
        draft={draft}
        min={today}
        error={searchError}
        searching={availability.isFetching}
        onChange={setDraft}
        onSubmit={handleSearch}
      />

      <main className="mx-auto max-w-5xl space-y-6 px-4 py-8">
        {/* Once a room is chosen the booking step takes over the page; "Choose a different room" brings the list back. */}
        {!selected && searched && facets && !availability.isError && (
          <FilterBar facets={facets} filters={filters} onChange={setFilters} />
        )}

        {!selected && loading && <LoadingRooms />}

        {availability.isError && searched && (
          <button
            type="button"
            onClick={() => availability.refetch()}
            className="min-h-11 rounded-lg border border-slate-300 bg-white px-4 py-2 font-medium text-slate-800 hover:bg-slate-50 focus-visible:outline focus-visible:outline-2 focus-visible:outline-indigo-600"
          >
            Try again
          </button>
        )}

        {!selected && searched && offers && (
          <AvailableRooms
            rooms={offers.rooms}
            nights={offers.nights}
            totalAvailable={offers.totalAvailable}
            filtered={hasFilters(filters)}
            onSelect={chooseRoom}
            onDetails={setDetail}
            onClearFilters={() => setFilters(NO_FILTERS)}
          />
        )}

        {selected && searched && offers && (
          <section aria-label="Your booking" className="grid gap-6 lg:grid-cols-[1fr_20rem] lg:items-start">
            <div ref={formRef} className="order-2 scroll-mt-4 lg:order-1">
              <GuestBookingForm
                room={selected}
                onSubmit={handleBook}
                submitting={booking.isLoading}
                serverError={bookingMessage(booking.error)}
                serverFieldErrors={fieldErrors(booking.error)}
                maxBirthDate={today}
              />
            </div>
            <div className="order-1 lg:sticky lg:top-4 lg:order-2">
              <BookingSummary
                room={selected}
                checkIn={searched.checkIn}
                checkOut={searched.checkOut}
                nights={offers.nights}
                estimate={estimate.currentData?.estimate}
                estimateLoading={estimate.isFetching}
                estimateError={estimate.error ? errorMessage(estimate.error) : null}
                onChangeRoom={() => setSelected(null)}
              />
            </div>
          </section>
        )}
      </main>

      {detail && offers && (
        <RoomDetailDialog room={detail} nights={offers.nights} onClose={() => setDetail(null)} onBook={chooseRoom} />
      )}
    </div>
  );
}

/** Placeholder cards while the first search for a set of dates loads. */
function LoadingRooms() {
  return (
    <div role="status" aria-busy="true" className="space-y-4">
      <p className="text-slate-700">Checking availability…</p>
      {[0, 1, 2].map((i) => (
        <div key={i} aria-hidden="true" className="h-52 animate-pulse rounded-2xl bg-slate-200" />
      ))}
    </div>
  );
}

/** One line above the submit button. When the server rejected specific fields they are shown next to
 *  each field, so this just points the guest at them instead of a generic "something went wrong". */
function bookingMessage(error: unknown): string | null {
  if (!error) return null;
  return Object.keys(fieldErrors(error)).length > 0 ? 'Please check the highlighted details.' : errorMessage(error);
}
