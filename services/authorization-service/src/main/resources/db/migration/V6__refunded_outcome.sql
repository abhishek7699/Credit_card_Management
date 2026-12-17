-- A settled payment that was refunded: its credit went back to the card.
ALTER TABLE authorization_records DROP CONSTRAINT chk_outcome;
ALTER TABLE authorization_records ADD CONSTRAINT chk_outcome
    CHECK (outcome IN ('AUTHORIZED', 'DECLINED', 'FAILED', 'RELEASED', 'REFUNDED'));
