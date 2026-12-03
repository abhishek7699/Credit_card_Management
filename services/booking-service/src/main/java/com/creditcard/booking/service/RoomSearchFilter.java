package com.creditcard.booking.service;

import com.creditcard.booking.domain.Room;

import java.math.BigDecimal;

/** The optional narrowing a guest applies to the free rooms. Any field may be null (no filter). */
public record RoomSearchFilter(String roomType, String view, Integer guests, BigDecimal maxNightlyRate) {

    public static final RoomSearchFilter NONE = new RoomSearchFilter(null, null, null, null);

    boolean matches(Room room) {
        return (roomType == null || roomType.equalsIgnoreCase(room.getRoomType()))
                && (view == null || view.equalsIgnoreCase(room.getRoomView()))
                && (guests == null || room.getMaxGuests() >= guests)
                && (maxNightlyRate == null || room.getNightlyRate().compareTo(maxNightlyRate) <= 0);
    }
}
