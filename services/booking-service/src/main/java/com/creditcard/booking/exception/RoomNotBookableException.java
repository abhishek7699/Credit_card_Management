package com.creditcard.booking.exception;

/** The room's current status does not allow a booking for the requested check-in
 *  (for example MAINTENANCE, or not VACANT_CLEAN when checking in today). */
public class RoomNotBookableException extends RuntimeException {
    public RoomNotBookableException(String message) {
        super(message);
    }
}
