package com.creditcard.booking.kafka.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Published on {@code booking.confirmed} when a guest's online booking is confirmed and they gave an email
 * address. Same envelope as the other topics (eventId, eventType, sourceService, occurredAt, payload).
 * Dates are ISO strings and amounts are exact decimals, so the consumer reads them without guessing a format.
 * Only what the confirmation email needs: no card data, no ID details.
 */
public record BookingConfirmedEvent(
        String eventId,
        String eventType,
        String sourceService,
        Instant occurredAt,
        Payload payload
) {
    public static final String TYPE = "BookingConfirmed";
    public static final String TOPIC = "booking.confirmed";

    public static BookingConfirmedEvent of(Payload payload, Instant now) {
        return new BookingConfirmedEvent(UUID.randomUUID().toString(), TYPE, "booking-service", now, payload);
    }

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

    public record Line(String costCode, String description, BigDecimal amount) {
    }
}
