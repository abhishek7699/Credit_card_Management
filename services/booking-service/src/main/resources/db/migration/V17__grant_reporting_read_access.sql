-- reporting-service builds the admin dashboard from booking data, read-only. It connects as its own database
-- user, reporting_ro, which can SELECT these four tables and nothing else: no INSERT/UPDATE/DELETE anywhere,
-- and no access to rooms, charges, idempotency keys or any other table. (The cluster runs --insecure, so the
-- user has no password; a secured cluster would set one.)
CREATE USER IF NOT EXISTS reporting_ro;
GRANT USAGE ON SCHEMA ${flyway:defaultSchema} TO reporting_ro;
GRANT SELECT ON TABLE bookings, checkout_bills, checkout_bill_lines, checkout_payment_attempts TO reporting_ro;
