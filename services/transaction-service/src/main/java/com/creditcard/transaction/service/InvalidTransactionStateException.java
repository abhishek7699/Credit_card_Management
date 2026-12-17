package com.creditcard.transaction.service;

import com.creditcard.transaction.domain.TransactionStatus;

import java.util.UUID;

/** The payment is not in a state the action needs (void needs AUTHORIZED, refund needs SETTLED). */
public class InvalidTransactionStateException extends RuntimeException {
    public InvalidTransactionStateException(UUID id, String action, TransactionStatus actual, TransactionStatus required) {
        super("Cannot " + action + " transaction " + id + ": status is " + actual + ", " + required + " is required");
    }
}
