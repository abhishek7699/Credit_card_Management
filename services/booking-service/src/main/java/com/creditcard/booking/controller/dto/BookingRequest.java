package com.creditcard.booking.controller.dto;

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
 * Submitted by front-desk staff on a guest's behalf. No card, of any kind, at this
 * step (FR-017) — the booking is confirmed immediately and the room's cost is
 * collected only at checkout, through {@link CheckOutRequest}. {@code firstName}, {@code lastName}, {@code govIdLast4}, {@code dateOfBirth},
 * {@code guestPhone}, {@code checkIn}, and {@code checkOut} are required; every other
 * field is optional (FR-018) — {@code adults}/{@code children} default to 1/0 when
 * left null, applied in {@code BookingService#createConfirmedBooking}, not here, since
 * bean validation has no notion of "default when absent."
 */
public record BookingRequest(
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
        String notes
) {
    /** A record's default toString prints every field; keep the guest's ID digits and date of birth out of logs. */
    @Override
    public String toString() {
        return "BookingRequest{roomId=" + roomId + ", checkIn=" + checkIn + ", checkOut=" + checkOut
                + ", govIdLast4=****, dateOfBirth=****}";
    }
}
