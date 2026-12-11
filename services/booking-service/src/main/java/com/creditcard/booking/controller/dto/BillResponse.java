package com.creditcard.booking.controller.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * A stay's checkout bill, ready to display: nothing here needs adding up by the caller.
 * {@code balanceDue} is what is still to be paid (the grand total less anything already paid);
 * for a stay that is not yet checked out the bill is worked out now, for a paid one it is the stored bill.
 */
public record BillResponse(
        UUID bookingId,
        String currency,
        List<Line> lines,
        BigDecimal subtotal,
        BigDecimal totalTax,
        BigDecimal grandTotal,
        BigDecimal balanceDue
) {
    public record Line(String costCode, String description, BigDecimal amount, boolean tax) {
    }
}
