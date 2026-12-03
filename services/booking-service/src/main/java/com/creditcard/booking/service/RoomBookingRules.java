package com.creditcard.booking.service;

import com.creditcard.booking.domain.Room;
import com.creditcard.booking.domain.RoomStatus;

import java.time.LocalDate;

/**
 * The single place that decides whether a room's current status lets it be booked for a
 * check-in date. Used by the availability search (so a room is never offered) and by booking
 * creation (so a request that skips the search is still refused), for guest and staff alike.
 * <ul>
 *   <li>check-in today (or earlier): only a VACANT_CLEAN room, since the guest arrives now;</li>
 *   <li>future check-in: anything but MAINTENANCE, since a DIRTY room is cleaned before arrival.</li>
 * </ul>
 * Overlap with other bookings is a separate check (booking_room_nights).
 */
final class RoomBookingRules {

    private RoomBookingRules() {
    }

    static boolean isBookable(Room room, LocalDate checkIn, LocalDate today) {
        return reasonNotBookable(room, checkIn, today) == null;
    }

    /** A guest/staff-readable reason the room cannot be booked, or null when it can. */
    static String reasonNotBookable(Room room, LocalDate checkIn, LocalDate today) {
        RoomStatus status = room.getStatus();
        if (status == RoomStatus.MAINTENANCE) {
            return "Room " + room.getRoomNumber() + " is under maintenance and cannot be booked";
        }
        if (!checkIn.isAfter(today) && status != RoomStatus.VACANT_CLEAN) {
            return "Room " + room.getRoomNumber() + " is not ready for a check-in today (it is "
                    + status.name().toLowerCase().replace('_', ' ') + "); choose a later date or another room";
        }
        return null;
    }
}
