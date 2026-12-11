package com.creditcard.booking.service;

import java.math.BigDecimal;
import java.util.List;

/** A stay's itemized bill. Every amount has exactly 2 decimals. {@code grandTotal = subtotal + totalTax}. */
public record Bill(List<BillLine> lines, BigDecimal subtotal, BigDecimal totalTax, BigDecimal grandTotal) {
}
