package com.creditcard.booking.service;

import java.math.BigDecimal;

/** One line on a bill. {@code tax} is true for the tax lines, so totals can be split without knowing the codes. */
public record BillLine(String costCode, String description, BigDecimal amount, boolean tax) {
}
