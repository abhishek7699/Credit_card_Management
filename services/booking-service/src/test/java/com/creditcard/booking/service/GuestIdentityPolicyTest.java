package com.creditcard.booking.service;

import com.creditcard.booking.exception.GuestIdentityException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GuestIdentityPolicyTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private final GuestIdentityPolicy policy = new GuestIdentityPolicy(18);

    @Test
    void guestUnder18_isRejectedOnDateOfBirth_withoutRepeatingTheDate() {
        assertThatThrownBy(() -> policy.validate(LocalDate.of(2010, 6, 1), TODAY))
                .isInstanceOf(GuestIdentityException.class)
                .hasMessage("The guest must be at least 18 years old")
                .extracting(e -> ((GuestIdentityException) e).getField()).isEqualTo("dateOfBirth");
    }

    @Test
    void guestTurning18Tomorrow_isStillRejected() {
        assertThatThrownBy(() -> policy.validate(TODAY.minusYears(18).plusDays(1), TODAY))
                .isInstanceOf(GuestIdentityException.class);
    }

    @Test
    void guestWhoTurns18Today_isAccepted() {
        assertThatCode(() -> policy.validate(TODAY.minusYears(18), TODAY)).doesNotThrowAnyException();
    }

    @Test
    void adult_isAccepted() {
        assertThatCode(() -> policy.validate(LocalDate.of(1990, 5, 17), TODAY)).doesNotThrowAnyException();
    }

    @Test
    void minimumAgeIsConfigurable() {
        GuestIdentityPolicy strict = new GuestIdentityPolicy(21);
        assertThatThrownBy(() -> strict.validate(TODAY.minusYears(20), TODAY))
                .isInstanceOf(GuestIdentityException.class)
                .hasMessage("The guest must be at least 21 years old");
        assertThatCode(() -> strict.validate(TODAY.minusYears(21), TODAY)).doesNotThrowAnyException();
    }

    @Test
    void missingDateOfBirth_isLeftToBeanValidation() {
        assertThatCode(() -> policy.validate(null, TODAY)).doesNotThrowAnyException();
    }
}
