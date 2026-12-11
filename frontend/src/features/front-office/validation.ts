/** Guest details, checked only for presence and shape here (the new identity fields not at all). Date windows, stay length and
 *  the room's availability are checked by the server, and its message is shown instead. */

export interface GuestFormValues {
  firstName: string;
  lastName: string;
  govIdLast4: string;
  dateOfBirth: string;
  guestPhone: string;
  guestEmail: string;
  adults: string;
  children: string;
}

export type GuestFormErrors = Partial<Record<keyof GuestFormValues, string>>;

export function validateGuestForm(values: GuestFormValues): GuestFormErrors {
  const errors: GuestFormErrors = {};
  // First/last name, ID last 4 and date of birth are checked by the server, which sends a message per field.
  if (!values.guestPhone.trim()) {
    errors.guestPhone = 'Enter a phone number';
  }
  const email = values.guestEmail.trim();
  if (email && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    errors.guestEmail = 'Enter a valid email address';
  }
  if (!/^\d+$/.test(values.adults) || Number(values.adults) < 1) {
    errors.adults = 'At least one adult';
  }
  if (!/^\d+$/.test(values.children)) {
    errors.children = 'Enter 0 or more';
  }
  return errors;
}
