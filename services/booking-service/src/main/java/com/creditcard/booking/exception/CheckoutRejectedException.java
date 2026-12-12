package com.creditcard.booking.exception;

/**
 * transaction-service refused the checkout charge before taking any payment: the card failed its basic checks,
 * did not pass Mastercard Account Validation, or Mastercard could not be asked. The message is transaction-service's
 * own fixed text (never card data) and is returned to the staff app as is. Staff can try another card.
 */
public class CheckoutRejectedException extends RuntimeException {

    public enum Kind {
        /** The card number, expiry or CVV failed the basic checks. HTTP 400. */
        CARD_INVALID,
        /** Mastercard Account Validation did not match the card. HTTP 402. */
        CARD_NOT_VERIFIED,
        /** Mastercard could not be asked, so the card was not approved. HTTP 503. */
        CARD_CHECK_UNAVAILABLE
    }

    private final Kind kind;

    public CheckoutRejectedException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind getKind() {
        return kind;
    }
}
