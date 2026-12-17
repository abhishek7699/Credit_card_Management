package com.creditcard.transaction.domain;

/**
 * PENDING -> AUTHORIZED | DECLINED | FAILED.
 * AUTHORIZED -> SETTLED (settlement captured it) or VOIDED (cancelled before settlement).
 * SETTLED -> REFUNDED (full amount).
 */
public enum TransactionStatus {

    PENDING,
    AUTHORIZED,
    DECLINED,
    FAILED,
    SETTLED,
    VOIDED,
    REFUNDED;

    public boolean isTerminal() {
        return this != PENDING;
    }
}
