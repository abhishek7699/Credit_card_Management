package com.creditcard.transaction.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The amount and currency rules: greater than 0, at most 2 decimals, at most the maximum; 3 uppercase letters, allowed. */
class AmountChecksTest {

    private final CardInputChecks checks = new CardInputChecks();   // defaults: max 50000.00, USD only

    @ParameterizedTest
    @ValueSource(strings = {"0.01", "1", "99.99", "100.00", "10.500", "50000", "50000.00", "1E+2"})
    void acceptsAGoodAmount(String amount) {
        assertThatCode(() -> checks.checkAmount(amount, "USD")).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1000.00", "-0.01", "-1"})
    void rejectsANegativeAmount(String amount) {
        assertThatThrownBy(() -> checks.checkAmount(amount, "USD"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("amount must be greater than 0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "0.0"})
    void rejectsZero(String amount) {
        assertThatThrownBy(() -> checks.checkAmount(amount, "USD"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("amount must be greater than 0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.001", "0.005", "99.999", "1.234"})
    void rejectsMoreThanTwoDecimalPlaces(String amount) {
        assertThatThrownBy(() -> checks.checkAmount(amount, "USD"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("amount must have at most 2 decimal places");
    }

    @ParameterizedTest
    @ValueSource(strings = {"50000.01", "50001", "1000000", "1E+9"})
    void rejectsAnAmountOverTheMaximum(String amount) {
        assertThatThrownBy(() -> checks.checkAmount(amount, "USD"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("amount must be at most 50000.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "abc", "12,50", "1.2.3", "NaN", "$5"})
    void rejectsAnAmountThatIsNotANumber(String amount) {
        assertThatThrownBy(() -> checks.checkAmount(amount, "USD"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("amount must be a valid decimal number");
    }

    @Test
    void rejectsANullAmount() {
        assertThatThrownBy(() -> checks.checkAmount(null, "USD"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("amount must be a valid decimal number");
    }

    @ParameterizedTest
    @ValueSource(strings = {"usd", "Usd", "US", "USDD", "U5D", "$$$", "", " "})
    void rejectsACurrencyThatIsNotThreeUppercaseLetters(String currency) {
        assertThatThrownBy(() -> checks.checkAmount("10.00", currency))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("currency_code must be 3 uppercase letters");
    }

    @Test
    void rejectsANullCurrency() {
        assertThatThrownBy(() -> checks.checkAmount("10.00", null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("currency_code must be 3 uppercase letters");
    }

    @Test
    void rejectsACurrencyThatIsNotInTheAllowedList() {
        assertThatThrownBy(() -> checks.checkAmount("10.00", "EUR"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("currency_code is not supported");
    }

    @Test
    void theLimitsComeFromConfiguration() {
        CardInputChecks custom = new CardInputChecks().withLimits(new BigDecimal("100.00"), Set.of("USD", "EUR"));

        assertThatCode(() -> custom.checkAmount("100.00", "EUR")).doesNotThrowAnyException();
        assertThatThrownBy(() -> custom.checkAmount("100.01", "EUR")).hasMessage("amount must be at most 100.00");
        assertThatThrownBy(() -> custom.checkAmount("10.00", "GBP")).hasMessage("currency_code is not supported");
    }
}
