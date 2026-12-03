import { useState, type KeyboardEvent } from 'react';
import type { RoomPhoto } from './types';

/** A large photo with previous/next buttons and thumbnails. Works with arrow keys. */
export function PhotoGallery({ photos }: { photos: RoomPhoto[] }) {
  const [index, setIndex] = useState(0);
  if (photos.length === 0) return null;
  const current = photos[index] ?? photos[0]!;

  function go(delta: number) {
    setIndex((i) => (i + delta + photos.length) % photos.length);
  }

  function onKeyDown(event: KeyboardEvent) {
    if (event.key === 'ArrowRight') go(1);
    if (event.key === 'ArrowLeft') go(-1);
  }

  return (
    <div role="group" aria-roledescription="carousel" aria-label="Room photos" onKeyDown={onKeyDown} className="space-y-2">
      <div className="relative overflow-hidden rounded-xl bg-slate-200">
        <img src={current.url} alt={current.alt} className="aspect-[3/2] w-full object-cover" />
        {photos.length > 1 && (
          <>
            <button
              type="button"
              onClick={() => go(-1)}
              aria-label="Previous photo"
              className="absolute left-2 top-1/2 flex h-11 w-11 -translate-y-1/2 items-center justify-center rounded-full bg-white/90 text-xl text-slate-900 shadow hover:bg-white focus-visible:outline focus-visible:outline-2 focus-visible:outline-indigo-600"
            >
              <span aria-hidden="true">‹</span>
            </button>
            <button
              type="button"
              onClick={() => go(1)}
              aria-label="Next photo"
              className="absolute right-2 top-1/2 flex h-11 w-11 -translate-y-1/2 items-center justify-center rounded-full bg-white/90 text-xl text-slate-900 shadow hover:bg-white focus-visible:outline focus-visible:outline-2 focus-visible:outline-indigo-600"
            >
              <span aria-hidden="true">›</span>
            </button>
          </>
        )}
      </div>
      <p aria-live="polite" className="text-center text-sm text-slate-700">
        Photo {index + 1} of {photos.length}: {current.alt}
      </p>
      {photos.length > 1 && (
        <ul className="flex gap-2">
          {photos.map((photo, i) => (
            <li key={photo.url} className="w-1/3">
              <button
                type="button"
                onClick={() => setIndex(i)}
                aria-label={`Show photo ${i + 1} of ${photos.length}`}
                aria-current={i === index}
                className={`block w-full overflow-hidden rounded-lg border-2 focus-visible:outline focus-visible:outline-2 focus-visible:outline-indigo-600 ${
                  i === index ? 'border-indigo-700' : 'border-transparent opacity-80 hover:opacity-100'
                }`}
              >
                <img src={photo.url} alt="" className="aspect-[3/2] w-full object-cover" />
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
