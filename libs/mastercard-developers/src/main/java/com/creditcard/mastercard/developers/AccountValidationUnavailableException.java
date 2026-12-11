package com.creditcard.mastercard.developers;

/**
 * Account Validation could not give an answer (network failure, timeout, 401, 5xx). This is NOT a
 * "card declined": callers must fail closed and let the guest retry. The message never carries the
 * request or response body, so it is safe to log.
 *
 * <p>{@link #getCorrelationId()} is Mastercard's correlation id from the response, when Mastercard sent a
 * response at all (a timeout or connection failure has none). Quote it when asking Mastercard about a call.
 */
public class AccountValidationUnavailableException extends RuntimeException {

    private final String correlationId;

    public AccountValidationUnavailableException(String message) {
        this(message, (String) null);
    }

    public AccountValidationUnavailableException(String message, Throwable cause) {
        super(message, cause);
        this.correlationId = null;
    }

    public AccountValidationUnavailableException(String message, String correlationId) {
        super(message);
        this.correlationId = correlationId;
    }

    /** Mastercard's correlation id for the failed call, or null when there was no response. */
    public String getCorrelationId() {
        return correlationId;
    }
}
