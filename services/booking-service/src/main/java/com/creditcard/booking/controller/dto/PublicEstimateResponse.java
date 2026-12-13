package com.creditcard.booking.controller.dto;

import java.time.LocalDate;
import java.util.UUID;

/** The guest's price preview for a room and dates, before booking. */
public record PublicEstimateResponse(
        UUID roomId,
        String roomNumber,
        String roomType,
        LocalDate checkIn,
        LocalDate checkOut,
        long nights,
        BillEstimate estimate
) {
}
