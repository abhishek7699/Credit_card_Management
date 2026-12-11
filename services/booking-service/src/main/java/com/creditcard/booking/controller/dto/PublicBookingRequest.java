package com.creditcard.booking.controller.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

/**
 * A guest's online booking: the same booking fields staff use, plus a card. The card is only
 * <em>checked</em> (Mastercard Account Validation, no charge) to guarantee the pay-later booking; it is
 * never stored. Staff bookings keep using {@link BookingRequest}, with no card.
 */
public record PublicBookingRequest(
        @NotNull UUID roomId,
        @NotNull LocalDate checkIn,
        @NotNull LocalDate checkOut,
        @NotBlank @Size(max = 100) String firstName,
        @NotBlank @Size(max = 100) String lastName,
        @NotBlank @Pattern(regexp = "^[A-Za-z0-9]{4}$", message = "Must be exactly 4 letters or digits") String govIdLast4,
        @NotNull @Past(message = "Must be a date in the past") LocalDate dateOfBirth,
        @NotBlank String guestPhone,
        String guestEmail,
        String visitingFrom,
        @Min(1) Integer adults,
        @Min(0) Integer children,
        LocalTime expectedArrivalTime,
        LocalTime expectedDepartureTime,
        String notes,
        @NotNull @Valid CardDetails card
) {
    public BookingRequest toBookingRequest() {
        return new BookingRequest(roomId, checkIn, checkOut, firstName, lastName, govIdLast4, dateOfBirth, guestPhone, guestEmail, visitingFrom,
                adults, children, expectedArrivalTime, expectedDepartureTime, notes);
    }

    /** Never print the card (CardDetails masks itself) or the guest's ID digits and date of birth. */
    @Override
    public String toString() {
        return "PublicBookingRequest{roomId=" + roomId + ", checkIn=" + checkIn + ", checkOut=" + checkOut
                + ", govIdLast4=****, dateOfBirth=****, card=" + card + "}";
    }
}
