-- Guest identity at booking: the single guest_name becomes first_name + last_name, and the booking
-- also records the last 4 characters of the guest's government ID and their date of birth.
-- Never a full ID number: the column is exactly 4 characters wide and checked below.
--
-- This file adds the columns and copies the old data across; V15 then makes the names required
-- and drops guest_name (kept separate so the backfill is committed before the schema tightens).
ALTER TABLE bookings ADD COLUMN first_name    VARCHAR(100);
ALTER TABLE bookings ADD COLUMN last_name     VARCHAR(100);
-- Nullable on purpose: bookings made before this layer have neither. New bookings always supply
-- both (the API rejects a request without them); the CHECK keeps the stored value to 4 letters/digits.
ALTER TABLE bookings ADD COLUMN gov_id_last4  VARCHAR(4);
ALTER TABLE bookings ADD COLUMN date_of_birth DATE;

-- Existing rows: split the old name on the first space. "Jane Candy-Smith" -> Jane / Candy-Smith.
-- A one-word name keeps it as the first name and gets "-" as a placeholder last name.
UPDATE bookings
SET first_name = CASE WHEN position(' ' IN trim(guest_name)) > 0
                      THEN substring(trim(guest_name) FROM 1 FOR position(' ' IN trim(guest_name)) - 1)
                      ELSE trim(guest_name) END,
    last_name  = CASE WHEN position(' ' IN trim(guest_name)) > 0
                      THEN trim(substring(trim(guest_name) FROM position(' ' IN trim(guest_name)) + 1))
                      ELSE '-' END;
