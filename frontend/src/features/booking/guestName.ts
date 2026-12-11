/** "First Last" for display. The backend stores the two parts separately. */
export function fullName(guest: { firstName: string; lastName: string }): string {
  return `${guest.firstName} ${guest.lastName}`;
}

/** "****1234": the ID's last 4 with the rest masked, as staff expect to see it. */
export function maskedId(last4: string): string {
  return `****${last4}`;
}
