package com.creditcard.transaction.service;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** One test group per rule. "Today" is fixed at 10 Dec 2026 so nothing here depends on the real date. */
class CardInputChecksTest {

    private static final String SEEDED_CARD = "4111111111111111";
    private static final String MASTERCARD_SANDBOX_CARD = "5102589999999913";

    private final CardInputChecks checks =
            new CardInputChecks(Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC));

    // ---- cards that must keep working ----

    @Test
    void acceptsTheSeededTestCard() {
        assertThatCode(() -> checks.check(SEEDED_CARD, "12/30", "123")).doesNotThrowAnyException();
    }

    @Test
    void acceptsMastercardsSandboxTestCard() {
        assertThatCode(() -> checks.check(MASTERCARD_SANDBOX_CARD, "10/50", "123")).doesNotThrowAnyException();
    }

    @Test
    void acceptsThirteenAndNineteenDigitCardsThatPassLuhn() {
        assertThatCode(() -> checks.check("4222222222222", "12/30", "123")).doesNotThrowAnyException();
        assertThatCode(() -> checks.check("6799990100000000019", "12/30", "123")).doesNotThrowAnyException();
    }

    // ---- card number ----

    @Test
    void rejectsANumberThatIsNotThirteenToNineteenDigits() {
        assertRejected(null, "12/30", "123", "card_number must be 13-19 digits");
        assertRejected("", "12/30", "123", "card_number must be 13-19 digits");
        assertRejected("411111111111", "12/30", "123", "card_number must be 13-19 digits");       // 12 digits
        assertRejected("41111111111111111111", "12/30", "123", "card_number must be 13-19 digits"); // 20 digits
        assertRejected("4111-1111-1111-1111", "12/30", "123", "card_number must be 13-19 digits");
        assertRejected("41111111111111a1", "12/30", "123", "card_number must be 13-19 digits");
    }

    @Test
    void rejectsANumberThatFailsTheLuhnCheck() {
        assertRejected("4111111111111112", "12/30", "123", "card_number is not a valid card number");
        assertRejected("1234567890123456", "12/30", "123", "card_number is not a valid card number");
    }

    @Test
    void luhnAcceptsAndRejectsKnownNumbers() {
        assertThat(CardInputChecks.passesLuhn(SEEDED_CARD)).isTrue();
        assertThat(CardInputChecks.passesLuhn(MASTERCARD_SANDBOX_CARD)).isTrue();
        assertThat(CardInputChecks.passesLuhn("4111111111111112")).isFalse();
    }

    // ---- expiry ----

    @Test
    void rejectsAMalformedExpiry() {
        for (String bad : new String[] {null, "", "1230", "12-30", "1/30", "12/2030", "00/30", "13/30", "ab/cd", " 12/30"}) {
            assertRejected(SEEDED_CARD, bad, "123", "card_expiry must be in MM/YY format");
        }
    }

    @Test
    void rejectsAnExpiryInThePast() {
        assertRejected(SEEDED_CARD, "11/26", "123", "card_expiry is in the past");   // last month
        assertRejected(SEEDED_CARD, "12/25", "123", "card_expiry is in the past");   // a year ago
        assertRejected(SEEDED_CARD, "01/00", "123", "card_expiry is in the past");
    }

    @Test
    void aCardIsGoodThroughTheEndOfItsExpiryMonth() {
        assertThatCode(() -> checks.check(SEEDED_CARD, "12/26", "123")).doesNotThrowAnyException(); // this month
        assertThatCode(() -> checks.check(SEEDED_CARD, "01/27", "123")).doesNotThrowAnyException(); // next month
    }

    // ---- CVV ----

    @Test
    void acceptsThreeOrFourDigitCvv() {
        assertThatCode(() -> checks.check(SEEDED_CARD, "12/30", "123")).doesNotThrowAnyException();
        assertThatCode(() -> checks.check(SEEDED_CARD, "12/30", "1234")).doesNotThrowAnyException();
    }

    @Test
    void rejectsACvvThatIsNotThreeOrFourDigits() {
        for (String bad : new String[] {null, "", "12", "12345", "abc", "12a", " 123"}) {
            assertRejected(SEEDED_CARD, "12/30", bad, "cvv must be 3 or 4 digits");
        }
    }

    // ---- order and safety ----

    @Test
    void reportsTheNumberFirstThenTheExpiryThenTheCvv() {
        assertRejected("1234", "bad", "x", "card_number must be 13-19 digits");
        assertRejected(SEEDED_CARD, "bad", "x", "card_expiry must be in MM/YY format");
        assertRejected(SEEDED_CARD, "12/30", "x", "cvv must be 3 or 4 digits");
    }

    @Test
    void messagesNeverContainTheCardData() {
        assertThatThrownBy(() -> checks.check("4111111111111112", "12/30", "987"))
                .hasMessageNotContaining("4111111111111112");
        assertThatThrownBy(() -> checks.check(SEEDED_CARD, "11/26", "987"))
                .hasMessageNotContaining("11/26");
        assertThatThrownBy(() -> checks.check(SEEDED_CARD, "12/30", "98"))
                .hasMessageNotContaining("98 ");
    }

    @Test
    void defaultConstructorUsesTheRealClock() {
        // 12/99 is good for decades, so this holds on any date the suite runs.
        assertThatCode(() -> new CardInputChecks().check(SEEDED_CARD, "12/99", "123")).doesNotThrowAnyException();
        assertThatThrownBy(() -> new CardInputChecks().check(SEEDED_CARD, "01/00", "123"))
                .hasMessage("card_expiry is in the past");
    }

    private void assertRejected(String number, String expiry, String cvv, String message) {
        assertThatThrownBy(() -> checks.check(number, expiry, cvv))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }
}
