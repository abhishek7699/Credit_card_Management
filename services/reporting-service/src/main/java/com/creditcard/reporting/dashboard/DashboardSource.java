package com.creditcard.reporting.dashboard;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Read-only access to the raw figures the dashboard is built from. */
public interface DashboardSource {

    /** One day's completed checkouts: how many, and the sum of their non-tax and tax bill lines. */
    record SalesDay(LocalDate day, long salesCount, BigDecimal exclTax, BigDecimal tax) {
    }

    /** A stay (not cancelled) overlapping the range. {@code guestKey} identifies the guest across stays. */
    record Stay(String guestKey, LocalDate checkIn, LocalDate checkOut) {
    }

    /** Card processing fees settled on one day. */
    record FeeDay(LocalDate day, BigDecimal fees) {
    }

    /** Card payments refunded on one day (the total of the refunded amounts, positive here). */
    record RefundDay(LocalDate day, BigDecimal refunds) {
    }

    List<SalesDay> salesByDay(LocalDate from, LocalDate to);

    List<RefundDay> refundsByDay(LocalDate from, LocalDate to);

    List<Stay> staysOverlapping(LocalDate from, LocalDate to);

    List<FeeDay> feesByDay(LocalDate from, LocalDate to);
}
