package com.creditcard.booking.exception;

/** A guest identity field failed a rule bean validation can't express (e.g. the minimum age).
 *  Mapped to 400 with {@code {field: message}}, the same shape as the other field errors. The
 *  message never contains the offending value. */
public class GuestIdentityException extends RuntimeException {

    private final String field;

    public GuestIdentityException(String field, String message) {
        super(message);
        this.field = field;
    }

    public String getField() { return field; }
}
