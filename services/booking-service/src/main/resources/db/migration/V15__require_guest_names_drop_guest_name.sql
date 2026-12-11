-- Second half of the guest identity change (see V14): names are now required, the old single
-- guest_name column is gone, and gov_id_last4 may only ever hold exactly 4 letters or digits.
ALTER TABLE bookings ALTER COLUMN first_name SET NOT NULL;
ALTER TABLE bookings ALTER COLUMN last_name SET NOT NULL;
ALTER TABLE bookings ADD CONSTRAINT chk_bookings_gov_id_last4 CHECK (gov_id_last4 ~ '^[A-Za-z0-9]{4}$');
ALTER TABLE bookings DROP COLUMN guest_name;
