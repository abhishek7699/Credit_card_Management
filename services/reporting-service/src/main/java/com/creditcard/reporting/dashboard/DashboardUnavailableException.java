package com.creditcard.reporting.dashboard;

/** The booking data the dashboard needs cannot be reached or is not configured. Mapped to 503. */
public class DashboardUnavailableException extends RuntimeException {
    public DashboardUnavailableException(String message) {
        super(message);
    }
}
