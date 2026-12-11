import { useState } from 'react';
import { useCreateBookingMutation } from './bookingApi';
import { validateBookingForm, type BookingFormErrors, type BookingFormState } from './validation';
import type { Booking } from '../../types/staff';
import { fieldErrors } from '../../components/fieldErrors';
import { fullName } from './guestName';
import { alertError, alertSuccess, btnPrimary, fieldError, fieldLabel, hint, input } from '../../components/ui';

const INITIAL: BookingFormState = {
  firstName: '',
  lastName: '',
  govIdLast4: '',
  dateOfBirth: '',
  guestPhone: '',
  checkIn: '',
  checkOut: '',
  guestEmail: '',
  visitingFrom: '',
  adults: '',
  children: '',
  expectedArrivalTime: '',
  expectedDepartureTime: '',
  notes: '',
};

function FieldError({ message }: { message: string | undefined }) {
  if (!message) return null;
  return <p className={fieldError}>{message}</p>;
}

interface BookingFormProps {
  roomId: string;
}

/** FR-017/FR-020: no card, of any kind, at this step -- the booking is confirmed
 *  synchronously, so a successful submit shows the confirmation directly from the
 *  mutation's own response (the full Booking), not an intermediate "awaiting
 *  payment" screen to poll. */
export function BookingForm({ roomId }: BookingFormProps) {
  const [values, setValues] = useState<BookingFormState>(INITIAL);
  const [errors, setErrors] = useState<BookingFormErrors>({});
  const [createBooking, { isLoading, isError, error }] = useCreateBookingMutation();
  const [confirmed, setConfirmed] = useState<Booking | null>(null);

  if (confirmed) {
    return (
      <div className={alertSuccess}>
        <p>Booking confirmed for {fullName(confirmed)}.</p>
        <p className="mt-1">Balance due at checkout: ${confirmed.balanceDue.toFixed(2)}</p>
      </div>
    );
  }

  function handleChange(field: keyof BookingFormState, value: string) {
    setValues((v) => ({ ...v, [field]: value }));
    setErrors((e) => {
      const next = { ...e };
      delete next[field];
      return next;
    });
  }

  const serverFields = fieldErrors(error);

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    const validationErrors = validateBookingForm(values);
    if (Object.keys(validationErrors).length > 0) {
      setErrors(validationErrors);
      return;
    }
    try {
      const result = await createBooking({
        roomId,
        firstName: values.firstName.trim(),
        lastName: values.lastName.trim(),
        govIdLast4: values.govIdLast4.trim(),
        dateOfBirth: values.dateOfBirth,
        guestPhone: values.guestPhone,
        checkIn: values.checkIn,
        checkOut: values.checkOut,
        ...(values.guestEmail.trim() && { guestEmail: values.guestEmail.trim() }),
        ...(values.visitingFrom.trim() && { visitingFrom: values.visitingFrom.trim() }),
        ...(values.adults.trim() && { adults: Number(values.adults) }),
        ...(values.children.trim() && { children: Number(values.children) }),
        ...(values.expectedArrivalTime && { expectedArrivalTime: values.expectedArrivalTime }),
        ...(values.expectedDepartureTime && { expectedDepartureTime: values.expectedDepartureTime }),
        ...(values.notes.trim() && { notes: values.notes.trim() }),
      }).unwrap();
      setConfirmed(result);
    } catch (err) {
      // isError is managed by RTK Query. When the server rejected specific fields, keep what was typed so
      // staff can correct just those; any other failure starts the form over.
      if (Object.keys(fieldErrors(err)).length === 0) setValues(INITIAL);
    }
  }

  return (
    <form onSubmit={handleSubmit} noValidate className="space-y-4">
      {isError && (
        <div role="alert" className={alertError}>
          {Object.keys(serverFields).length > 0
            ? 'Please fix the highlighted details and tap Submit Booking again.'
            : "The booking didn't go through. Check the details and tap Submit Booking to try again."}
        </div>
      )}

      <div className="grid grid-cols-2 gap-4">
        <div>
          <label htmlFor="firstName" className={fieldLabel}>
            First Name
          </label>
          <input
            id="firstName"
            type="text"
            value={values.firstName}
            onChange={(e) => handleChange('firstName', e.target.value)}
            maxLength={100}
            className={input}
          />
          <FieldError message={errors.firstName ?? serverFields['firstName']} />
        </div>
        <div>
          <label htmlFor="lastName" className={fieldLabel}>
            Last Name
          </label>
          <input
            id="lastName"
            type="text"
            value={values.lastName}
            onChange={(e) => handleChange('lastName', e.target.value)}
            maxLength={100}
            className={input}
          />
          <FieldError message={errors.lastName ?? serverFields['lastName']} />
        </div>
      </div>

      <div className="grid grid-cols-2 gap-4">
        <div>
          <label htmlFor="govIdLast4" className={fieldLabel}>
            Government ID <span className={hint}>(last 4 digits)</span>
          </label>
          <input
            id="govIdLast4"
            type="text"
            value={values.govIdLast4}
            onChange={(e) => handleChange('govIdLast4', e.target.value)}
            maxLength={4}
            autoComplete="off"
            className={input}
          />
          <FieldError message={errors.govIdLast4 ?? serverFields['govIdLast4']} />
        </div>
        <div>
          <label htmlFor="dateOfBirth" className={fieldLabel}>
            Date of Birth
          </label>
          <input
            id="dateOfBirth"
            type="date"
            value={values.dateOfBirth}
            onChange={(e) => handleChange('dateOfBirth', e.target.value)}
            className={input}
          />
          <FieldError message={errors.dateOfBirth ?? serverFields['dateOfBirth']} />
        </div>
      </div>

      <div>
        <label htmlFor="guestPhone" className={fieldLabel}>
          Phone
        </label>
        <input
          id="guestPhone"
          type="tel"
          value={values.guestPhone}
          onChange={(e) => handleChange('guestPhone', e.target.value)}
          className={input}
        />
        <FieldError message={errors.guestPhone} />
      </div>

      <div>
        <label htmlFor="guestEmail" className={fieldLabel}>
          Email <span className={hint}>(optional)</span>
        </label>
        <input
          id="guestEmail"
          type="email"
          value={values.guestEmail}
          onChange={(e) => handleChange('guestEmail', e.target.value)}
          className={input}
        />
      </div>

      <div>
        <label htmlFor="visitingFrom" className={fieldLabel}>
          Visiting From <span className={hint}>(optional)</span>
        </label>
        <input
          id="visitingFrom"
          type="text"
          value={values.visitingFrom}
          onChange={(e) => handleChange('visitingFrom', e.target.value)}
          className={input}
        />
      </div>

      <div className="grid grid-cols-2 gap-4">
        <div>
          <label htmlFor="adults" className={fieldLabel}>
            Adults <span className={hint}>(default 1)</span>
          </label>
          <input
            id="adults"
            type="number"
            min={1}
            inputMode="numeric"
            value={values.adults}
            onChange={(e) => handleChange('adults', e.target.value)}
            className={input}
          />
          <FieldError message={errors.adults} />
        </div>
        <div>
          <label htmlFor="children" className={fieldLabel}>
            Children <span className={hint}>(default 0)</span>
          </label>
          <input
            id="children"
            type="number"
            min={0}
            inputMode="numeric"
            value={values.children}
            onChange={(e) => handleChange('children', e.target.value)}
            className={input}
          />
          <FieldError message={errors.children} />
        </div>
      </div>

      <div className="grid grid-cols-2 gap-4">
        <div>
          <label htmlFor="checkIn" className={fieldLabel}>
            Check-in
          </label>
          <input
            id="checkIn"
            type="date"
            value={values.checkIn}
            onChange={(e) => handleChange('checkIn', e.target.value)}
            className={input}
          />
          <FieldError message={errors.checkIn} />
        </div>
        <div>
          <label htmlFor="checkOut" className={fieldLabel}>
            Check-out
          </label>
          <input
            id="checkOut"
            type="date"
            value={values.checkOut}
            onChange={(e) => handleChange('checkOut', e.target.value)}
            className={input}
          />
          <FieldError message={errors.checkOut} />
        </div>
      </div>

      <div className="grid grid-cols-2 gap-4">
        <div>
          <label htmlFor="expectedArrivalTime" className={fieldLabel}>
            Expected Arrival <span className={hint}>(optional)</span>
          </label>
          <input
            id="expectedArrivalTime"
            type="time"
            value={values.expectedArrivalTime}
            onChange={(e) => handleChange('expectedArrivalTime', e.target.value)}
            className={input}
          />
        </div>
        <div>
          <label htmlFor="expectedDepartureTime" className={fieldLabel}>
            Expected Departure <span className={hint}>(optional)</span>
          </label>
          <input
            id="expectedDepartureTime"
            type="time"
            value={values.expectedDepartureTime}
            onChange={(e) => handleChange('expectedDepartureTime', e.target.value)}
            className={input}
          />
        </div>
      </div>

      <div>
        <label htmlFor="notes" className={fieldLabel}>
          Notes <span className={hint}>(optional)</span>
        </label>
        <textarea
          id="notes"
          value={values.notes}
          onChange={(e) => handleChange('notes', e.target.value)}
          className={input}
        />
      </div>

      <button
        type="submit"
        disabled={isLoading}
        className={btnPrimary}
      >
        {isLoading ? 'Submitting…' : 'Submit Booking'}
      </button>
    </form>
  );
}
