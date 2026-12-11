-- The itemized bill for a stay, written in the same transaction as the checkout attempt it is charged
-- through (so the stored bill and the amount sent for payment can never disagree). One bill per
-- attempt; a zero-balance checkout (no attempt, no payment call) stores its bill with a null attempt_id.
-- Reporting reads these tables later: is_tax separates tax lines from everything else.
CREATE TABLE checkout_bills (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    booking_id  UUID NOT NULL REFERENCES bookings (id),
    attempt_id  UUID UNIQUE REFERENCES checkout_payment_attempts (id),
    subtotal    DECIMAL(10, 2) NOT NULL,
    total_tax   DECIMAL(10, 2) NOT NULL,
    grand_total DECIMAL(10, 2) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_checkout_bills_booking_id ON checkout_bills (booking_id);

CREATE TABLE checkout_bill_lines (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    bill_id     UUID NOT NULL REFERENCES checkout_bills (id),
    position    INT4 NOT NULL,
    cost_code   VARCHAR(30) NOT NULL,
    description VARCHAR(500) NOT NULL,
    amount      DECIMAL(10, 2) NOT NULL,
    is_tax      BOOLEAN NOT NULL
);

CREATE INDEX idx_checkout_bill_lines_bill_id ON checkout_bill_lines (bill_id);
