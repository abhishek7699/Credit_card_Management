import type { ReactElement } from 'react';

/** Small outline icons for amenities and facts. Decorative (aria-hidden): the label next to each icon
 *  carries the meaning. */
const PATHS: Record<string, ReactElement> = {
  WIFI: <path d="M2 9a15 15 0 0 1 20 0M5 12.5a10 10 0 0 1 14 0M8.5 16a5 5 0 0 1 7 0M12 19.5h.01" />,
  TV: <path d="M3 6h18v11H3zM8 21h8M12 17v4" />,
  AIR_CONDITIONING: <path d="M12 2v20M4.9 6l14.2 12M19.1 6 4.9 18M9 3l3 2 3-2M9 21l3-2 3 2" />,
  MINIBAR: <path d="M6 3h12v18H6zM6 10h12M9 6v1M9 13v4" />,
  DESK: <path d="M3 9h18M5 9v11M19 9v11M8 9v5h8V9" />,
  BREAKFAST: <path d="M4 9h12v5a5 5 0 0 1-5 5H9a5 5 0 0 1-5-5zM16 10h2a2 2 0 0 1 0 4h-2M7 3v3M11 3v3" />,
  BED: <path d="M3 18V7M3 14h18v4M21 14v-2a3 3 0 0 0-3-3h-7v5M7 11.5h.01" />,
  SIZE: <path d="M4 4h6M4 4v6M20 20h-6M20 20v-6M4 20l6-6M20 4l-6 6" />,
  GUESTS: <path d="M9 11a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7zM2.5 20a6.5 6.5 0 0 1 13 0M16 4.5a3.5 3.5 0 0 1 0 6.5M18 14a6.5 6.5 0 0 1 3.5 6" />,
  VIEW: <path d="M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12zM12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6z" />,
  BATH: <path d="M3 12h18v3a4 4 0 0 1-4 4H7a4 4 0 0 1-4-4zM6 12V6a2 2 0 0 1 4 0M6 19l-1 2M18 19l1 2" />,
  FLOOR: <path d="M3 8l9-5 9 5-9 5zM3 12l9 5 9-5M3 16l9 5 9-5" />,
  CHECK: <path d="M5 12.5l4.5 4.5L19 7.5" />,
  LOCK: <path d="M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3" />,
  CARD: <path d="M3 6h18v12H3zM3 10h18M7 15h4" />,
  CLOCK: <path d="M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 7v5l3 2" />,
};

export function Icon({ name, className = 'h-5 w-5' }: { name: string; className?: string }) {
  return (
    <svg
      aria-hidden="true"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.7"
      strokeLinecap="round"
      strokeLinejoin="round"
      className={className}
    >
      {PATHS[name] ?? PATHS['CHECK']}
    </svg>
  );
}
