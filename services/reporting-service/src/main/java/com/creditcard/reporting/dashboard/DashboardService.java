package com.creditcard.reporting.dashboard;

import com.creditcard.reporting.exception.InvalidDateRangeException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Builds the dashboard from {@link DashboardSource}. All arithmetic is BigDecimal, kept to 2 decimals. */
@Service
public class DashboardService {

    static final int MAX_DAYS = 366;
    static final String CURRENCY = "USD";
    static final String EXPENDITURE_LABEL = "Processing fees";
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);

    private final DashboardSource source;

    public DashboardService(DashboardSource source) {
        this.source = source;
    }

    public DashboardResponse dashboard(LocalDate from, LocalDate to) {
        validate(from, to);

        Map<LocalDate, DashboardSource.SalesDay> sales = new HashMap<>();
        source.salesByDay(from, to).forEach(s -> sales.put(s.day(), s));
        Map<LocalDate, BigDecimal> refunds = new HashMap<>();
        source.refundsByDay(from, to).forEach(r -> refunds.merge(r.day(), money(r.refunds()), BigDecimal::add));
        Map<LocalDate, BigDecimal> fees = new HashMap<>();
        source.feesByDay(from, to).forEach(f -> fees.merge(f.day(), money(f.fees()), BigDecimal::add));
        List<DashboardSource.Stay> stays = source.staysOverlapping(from, to);

        List<DashboardResponse.Day> daily = new ArrayList<>();
        long totalSales = 0;
        BigDecimal totalExcl = ZERO;
        BigDecimal totalTax = ZERO;
        BigDecimal totalFees = ZERO;
        BigDecimal totalRefunds = ZERO;
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            DashboardSource.SalesDay s = sales.get(day);
            long salesCount = s == null ? 0 : s.salesCount();
            BigDecimal excl = s == null ? ZERO : money(s.exclTax());
            BigDecimal tax = s == null ? ZERO : money(s.tax());
            BigDecimal expenditure = fees.getOrDefault(day, ZERO);
            // A refund is negative revenue.
            BigDecimal refunded = refunds.getOrDefault(day, ZERO).negate();
            daily.add(new DashboardResponse.Day(day, guestsInHouse(stays, day), salesCount,
                    excl, tax, refunded, excl.add(tax).add(refunded), expenditure,
                    excl.subtract(expenditure).add(refunded)));
            totalRefunds = totalRefunds.add(refunded);
            totalSales += salesCount;
            totalExcl = totalExcl.add(excl);
            totalTax = totalTax.add(tax);
            totalFees = totalFees.add(expenditure);
        }

        Set<String> guests = new HashSet<>();
        stays.forEach(stay -> guests.add(stay.guestKey()));
        return new DashboardResponse(from, to, CURRENCY, EXPENDITURE_LABEL, guests.size(), totalSales,
                totalExcl, totalTax, totalRefunds, totalExcl.add(totalTax).add(totalRefunds), totalFees,
                totalExcl.subtract(totalFees).add(totalRefunds), List.copyOf(daily));
    }

    /** from must not be after to, and the range (both ends included) is at most 366 days. */
    static void validate(LocalDate from, LocalDate to) {
        if (from.isAfter(to)) {
            throw new InvalidDateRangeException("'from' must not be after 'to'");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw new InvalidDateRangeException("The date range can be at most " + MAX_DAYS + " days");
        }
    }

    private static long guestsInHouse(List<DashboardSource.Stay> stays, LocalDate day) {
        Set<String> guests = new HashSet<>();
        for (DashboardSource.Stay stay : stays) {
            if (!stay.checkIn().isAfter(day) && !stay.checkOut().isBefore(day)) {
                guests.add(stay.guestKey());
            }
        }
        return guests.size();
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }
}
