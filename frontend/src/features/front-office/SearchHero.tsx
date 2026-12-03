import type { FormEvent } from 'react';

export interface Dates {
  checkIn: string;
  checkOut: string;
}

interface SearchHeroProps {
  greeting: string;
  draft: Dates;
  min: string;
  error: string | null;
  searching: boolean;
  onChange: (dates: Dates) => void;
  onSubmit: (event: FormEvent) => void;
}

const dateInput =
  'mt-1 min-h-12 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-base text-slate-900 focus-visible:outline focus-visible:outline-2 focus-visible:outline-indigo-600';

/** The welcoming top of the page: the time-of-day greeting and the date search. */
export function SearchHero({ greeting, draft, min, error, searching, onChange, onSubmit }: SearchHeroProps) {
  return (
    <header className="relative overflow-hidden bg-gradient-to-br from-slate-900 via-indigo-900 to-teal-700 text-white">
      <svg aria-hidden="true" className="absolute inset-0 h-full w-full opacity-10" xmlns="http://www.w3.org/2000/svg">
        <defs>
          <pattern id="hero-dots" width="28" height="28" patternUnits="userSpaceOnUse">
            <circle cx="2" cy="2" r="1.5" fill="white" />
          </pattern>
        </defs>
        <rect width="100%" height="100%" fill="url(#hero-dots)" />
      </svg>
      <div className="relative mx-auto max-w-5xl px-4 pb-10 pt-12 sm:pt-16">
        <h1 className="text-4xl font-bold tracking-tight sm:text-5xl">{greeting}. Welcome.</h1>
        <p className="mt-3 max-w-xl text-lg text-indigo-100">Choose your dates to see the rooms that are free.</p>
        <form
          aria-label="Find a room"
          onSubmit={onSubmit}
          noValidate
          className="mt-8 grid gap-4 rounded-2xl bg-white p-4 text-slate-900 shadow-xl sm:grid-cols-[1fr_1fr_auto] sm:items-end sm:p-5"
        >
          <label className="text-sm font-medium text-slate-800">
            Check-in
            <input
              type="date"
              name="checkIn"
              min={min}
              value={draft.checkIn}
              onChange={(e) => onChange({ ...draft, checkIn: e.target.value })}
              className={dateInput}
            />
          </label>
          <label className="text-sm font-medium text-slate-800">
            Check-out
            <input
              type="date"
              name="checkOut"
              min={draft.checkIn || min}
              value={draft.checkOut}
              onChange={(e) => onChange({ ...draft, checkOut: e.target.value })}
              className={dateInput}
            />
          </label>
          <button
            type="submit"
            disabled={searching}
            className="min-h-12 rounded-lg bg-indigo-700 px-6 py-2 text-base font-semibold text-white hover:bg-indigo-800 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 disabled:opacity-60"
          >
            Search rooms
          </button>
          {error && (
            <p role="alert" className="rounded-lg bg-red-50 p-3 text-red-800 sm:col-span-3">
              {error}
            </p>
          )}
        </form>
      </div>
    </header>
  );
}
