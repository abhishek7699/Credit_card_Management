package com.creditcard.booking.exception;

import java.util.UUID;

/** A stay that was checked out before itemized bills existed has no stored bill to show. */
public class BillNotFoundException extends RuntimeException {
    public BillNotFoundException(UUID bookingId) {
        super("No itemized bill was stored for booking " + bookingId);
    }
}
