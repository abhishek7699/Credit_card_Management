/** The message the server sent with a failed request, exactly as sent, or null when it sent none. The backend
 *  decides what to say (and words it for people); screens only show it. */
export function serverMessage(error: unknown): string | null {
  if (typeof error === 'object' && error !== null) {
    const { data } = error as { data?: unknown };
    if (typeof data === 'object' && data !== null && 'error' in data) {
      const message = (data as { error: unknown }).error;
      if (typeof message === 'string' && message.length > 0) {
        return message;
      }
    }
  }
  return null;
}

/** The message to show a guest for a failed request. The server's own rule message
 *  (e.g. "a stay can be at most 14 nights") is shown as-is when it sends one. */
export function errorMessage(error: unknown): string {
  const message = serverMessage(error);
  if (message !== null) {
    return capitalise(message);
  }
  if (typeof error === 'object' && error !== null && (error as { status?: unknown }).status === 409) {
    return 'That room was just booked for those dates. Please choose another room.';
  }
  return 'Something went wrong. Please try again.';
}

function capitalise(text: string): string {
  return text.charAt(0).toUpperCase() + text.slice(1);
}
