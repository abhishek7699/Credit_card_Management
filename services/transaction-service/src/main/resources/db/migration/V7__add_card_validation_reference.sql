-- Mastercard Account Validation on payments. The only thing kept from that check is OUR reference id for the
-- call (e.g. AVM_ + 16 hex characters), so a transaction can be traced to its validation. Never the card
-- number, expiry or CVV. NULL when the card was not checked (not a Mastercard card, or the switch is off).
ALTER TABLE transactions ADD COLUMN card_validation_reference VARCHAR(64);
