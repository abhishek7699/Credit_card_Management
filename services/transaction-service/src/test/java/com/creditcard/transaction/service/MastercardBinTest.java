package com.creditcard.transaction.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Mastercard is BIN 51 to 55, or 2221 to 2720. Everything else (Visa, Amex, ...) is not checked. */
class MastercardBinTest {

    @Test
    void recognisesTheFiftyOneToFiftyFiveRange() {
        for (String prefix : new String[] {"51", "52", "53", "54", "55"}) {
            assertThat(MastercardBin.matches(prefix + "00000000000000")).as(prefix).isTrue();
        }
    }

    @Test
    void recognisesTheTwoThousandTwoHundredTwentyOneToTwentySevenHundredTwentyRange() {
        assertThat(MastercardBin.matches("2221000000000009")).isTrue(); // first
        assertThat(MastercardBin.matches("2500000000000000")).isTrue();
        assertThat(MastercardBin.matches("2720999999999996")).isTrue(); // last
    }

    @Test
    void rejectsJustOutsideBothRanges() {
        assertThat(MastercardBin.matches("5000000000000000")).isFalse();
        assertThat(MastercardBin.matches("5600000000000000")).isFalse();
        assertThat(MastercardBin.matches("2220999999999999")).isFalse();
        assertThat(MastercardBin.matches("2721000000000000")).isFalse();
    }

    @Test
    void visaAmexDiscoverAndTheSandboxCardsAreSortedCorrectly() {
        assertThat(MastercardBin.matches("4111111111111111")).isFalse(); // Visa (the seeded test card)
        assertThat(MastercardBin.matches("4000000000000002")).isFalse(); // Visa
        assertThat(MastercardBin.matches("378282246310005")).isFalse();  // Amex
        assertThat(MastercardBin.matches("6011111111111117")).isFalse(); // Discover
        assertThat(MastercardBin.matches("5102589999999913")).isTrue();  // Mastercard sandbox card
    }

    @Test
    void tooShortOrMissingIsNotMastercard() {
        assertThat(MastercardBin.matches(null)).isFalse();
        assertThat(MastercardBin.matches("")).isFalse();
        assertThat(MastercardBin.matches("512")).isFalse();
    }
}
