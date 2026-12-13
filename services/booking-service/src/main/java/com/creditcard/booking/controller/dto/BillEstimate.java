package com.creditcard.booking.controller.dto;

import com.creditcard.booking.service.Bill;

import java.math.BigDecimal;
import java.util.List;

/**
 * A stay's estimated bill, ready to display: nothing here needs adding up by the caller. It is worked out
 * by the same calculator as the checkout bill, with no extras (they are not known until the guest stays),
 * so the figures are what checkout would charge for the room alone.
 */
public record BillEstimate(
        String currency,
        List<BillResponse.Line> lines,
        BigDecimal subtotal,
        BigDecimal totalTax,
        BigDecimal estimatedTotal
) {

    /** The display form of a calculated bill: every figure is the calculator's, copied as is. */
    public static BillEstimate of(Bill bill, String currency) {
        List<BillResponse.Line> lines = bill.lines().stream()
                .map(l -> new BillResponse.Line(l.costCode(), l.description(), l.amount(), l.tax()))
                .toList();
        return new BillEstimate(currency, lines, bill.subtotal(), bill.totalTax(), bill.grandTotal());
    }
}
