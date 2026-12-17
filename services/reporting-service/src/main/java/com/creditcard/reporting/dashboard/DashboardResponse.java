package com.creditcard.reporting.dashboard;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * The admin dashboard for {@code from}..{@code to} (both inclusive). Every figure is worked out here,
 * with BigDecimal; the frontend only displays them.
 *
 * <ul>
 *   <li>{@code guestCount}: distinct guests with a stay that includes at least one day of the range
 *       (arrival and departure days count).</li>
 *   <li>{@code salesCount}: completed checkouts whose check-out date is in the range.</li>
 *   <li>{@code revenueExclTax} / {@code taxCollected}: the non-tax / tax lines of those checkouts' bills.</li>
 *   <li>{@code refunds}: card payments refunded in the range, as a negative amount (negative revenue); zero
 *       when none. Voided payments never appear. {@code revenueInclTax = revenueExclTax + taxCollected + refunds}.</li>
 *   <li>{@code expenditure}: card processing fees from settlement, by settlement date. Labelled
 *       {@code expenditureLabel} ("Processing fees") for now.</li>
 *   <li>{@code netSales = revenueExclTax - expenditure + refunds}.</li>
 * </ul>
 * {@code daily} has one entry per day of the range, zero-filled.
 */
public record DashboardResponse(
        LocalDate from,
        LocalDate to,
        String currency,
        String expenditureLabel,
        long guestCount,
        long salesCount,
        BigDecimal revenueExclTax,
        BigDecimal taxCollected,
        BigDecimal refunds,
        BigDecimal revenueInclTax,
        BigDecimal expenditure,
        BigDecimal netSales,
        List<Day> daily
) {
    /** The same figures for one day. {@code guestCount} here is guests in house that day. */
    public record Day(
            LocalDate date,
            long guestCount,
            long salesCount,
            BigDecimal revenueExclTax,
            BigDecimal taxCollected,
            BigDecimal refunds,
            BigDecimal revenueInclTax,
            BigDecimal expenditure,
            BigDecimal netSales
    ) {
    }
}
