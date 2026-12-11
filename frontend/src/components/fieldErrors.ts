/** The per-field messages the backend sends with a 400, e.g. {"govIdLast4": "Must be exactly 4 letters or digits"}.
 *  The frontend only shows them next to the matching field; the backend decides what is valid.
 *  A body shaped {"error": "..."} is a whole-request message, not a field error, so it is skipped. */
export function fieldErrors(error: unknown): Record<string, string> {
  if (typeof error !== 'object' || error === null) return {};
  const { data, status } = error as { data?: unknown; status?: unknown };
  if (status !== 400 || typeof data !== 'object' || data === null) return {};
  const found: Record<string, string> = {};
  for (const [field, message] of Object.entries(data)) {
    if (field !== 'error' && typeof message === 'string' && message.length > 0) found[field] = message;
  }
  return found;
}
