package com.creditcard.transaction.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.YearMonth;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Basic checks on the card a caller submits, run BEFORE the card is tokenized or anything is stored.
 * They reject obvious mistakes cheaply; they say nothing about whether the card is real (that is the
 * issuer's, or Mastercard Account Validation's, job).
 *
 * <p>Every failure is an {@link IllegalArgumentException} with a fixed message. The message never contains
 * the card number, expiry or CVV, so it is safe to return to the caller and to log. Nothing is stored here.
 */
@Component
public class CardInputChecks {

    private static final Pattern PAN = Pattern.compile("\\d{13,19}");
    private static final Pattern EXPIRY = Pattern.compile("(0[1-9]|1[0-2])/(\\d{2})");
    private static final Pattern CVV = Pattern.compile("\\d{3,4}");

    private final Clock clock;

    @Autowired
    public CardInputChecks() {
        this(Clock.systemUTC());
    }

    /** For tests: a fixed clock makes the "in the past" rule independent of today's date. */
    public CardInputChecks(Clock clock) {
        this.clock = clock;
    }

    /**
     * Checks number, then expiry, then CVV, and throws on the first problem.
     *
     * @param expiry MM/YY. A card is good through the last day of that month.
     * @throws IllegalArgumentException with a fixed message (never the value) when a rule fails
     */
    public void check(String cardNumber, String expiry, String cvv) {
        if (cardNumber == null || !PAN.matcher(cardNumber).matches()) {
            throw new IllegalArgumentException("card_number must be 13-19 digits");
        }
        if (!passesLuhn(cardNumber)) {
            throw new IllegalArgumentException("card_number is not a valid card number");
        }
        Matcher expiryMatch = expiry == null ? null : EXPIRY.matcher(expiry);
        if (expiryMatch == null || !expiryMatch.matches()) {
            throw new IllegalArgumentException("card_expiry must be in MM/YY format");
        }
        YearMonth expires = YearMonth.of(2000 + Integer.parseInt(expiryMatch.group(2)),
                Integer.parseInt(expiryMatch.group(1)));
        if (expires.isBefore(YearMonth.now(clock))) {
            throw new IllegalArgumentException("card_expiry is in the past");
        }
        if (cvv == null || !CVV.matcher(cvv).matches()) {
            throw new IllegalArgumentException("cvv must be 3 or 4 digits");
        }
    }

    /** The Luhn checksum: double every second digit from the right, sum the digits, expect a multiple of 10. */
    static boolean passesLuhn(String digits) {
        int sum = 0;
        boolean doubleIt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (doubleIt) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            doubleIt = !doubleIt;
        }
        return sum % 10 == 0;
    }
}
