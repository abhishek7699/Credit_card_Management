package com.creditcard.booking.service;

import com.creditcard.booking.exception.GuestIdentityException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.Period;

/**
 * The age rule for the guest on a booking: at least {@code booking.guest.min-age} years old on the
 * day of the request (default 18). The date of birth itself is checked by bean validation (required,
 * in the past); this is the part that needs configuration. Error messages never repeat the date.
 */
@Component
public class GuestIdentityPolicy {

    private final int minAge;

    public GuestIdentityPolicy(@Value("${booking.guest.min-age:18}") int minAge) {
        this.minAge = minAge;
    }

    public void validate(LocalDate dateOfBirth, LocalDate today) {
        if (dateOfBirth != null && Period.between(dateOfBirth, today).getYears() < minAge) {
            throw new GuestIdentityException("dateOfBirth", "The guest must be at least " + minAge + " years old");
        }
    }

    public int getMinAge() { return minAge; }
}
