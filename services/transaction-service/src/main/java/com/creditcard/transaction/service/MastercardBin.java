package com.creditcard.transaction.service;

/**
 * Tells a Mastercard card from any other by its first digits (the BIN range): 51 to 55, or 2221 to 2720.
 * Visa, Amex and the rest are not Mastercard, so Mastercard Account Validation is never called for them.
 * Expects digits only; {@link CardInputChecks} has already checked that by the time this runs.
 */
final class MastercardBin {

    private MastercardBin() {
    }

    static boolean matches(String pan) {
        if (pan == null || pan.length() < 4) {
            return false;
        }
        int firstTwo = Integer.parseInt(pan.substring(0, 2));
        if (firstTwo >= 51 && firstTwo <= 55) {
            return true;
        }
        int firstFour = Integer.parseInt(pan.substring(0, 4));
        return firstFour >= 2221 && firstFour <= 2720;
    }
}
