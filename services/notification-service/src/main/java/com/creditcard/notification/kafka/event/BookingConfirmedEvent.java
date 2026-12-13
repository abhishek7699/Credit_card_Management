package com.creditcard.notification.kafka.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Inbound event on {@code booking.confirmed}, published by booking-service when a guest's online booking is
 * confirmed and they gave an email address. Same envelope as the other topics. Carries the estimated bill
 * lines so the email shows exactly what the guest saw when booking.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BookingConfirmedEvent(
        String eventId,
        String eventType,
        String sourceService,
        Instant occurredAt,
        Payload payload
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Payload(
            String bookingId,
            String guestEmail,
            String guestName,
            String roomNumber,
            String roomType,
            String checkIn,
            String checkOut,
            long nights,
            String currency,
            List<Line> lines,
            BigDecimal subtotal,
            BigDecimal totalTax,
            BigDecimal estimatedTotal
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Line(String costCode, String description, BigDecimal amount) {
    }
}
