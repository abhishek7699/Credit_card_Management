-- A settled payment can be refunded (status REFUNDED); a payment voided before settlement is VOIDED.
ALTER TABLE settlement_transactions ADD COLUMN refunded_at TIMESTAMPTZ;
