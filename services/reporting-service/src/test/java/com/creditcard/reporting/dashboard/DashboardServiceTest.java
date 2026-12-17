package com.creditcard.reporting.dashboard;

import com.creditcard.reporting.exception.InvalidDateRangeException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Fixed sample data, every number worked out by hand in the comments. */
class DashboardServiceTest {

    private static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1);
    private static final LocalDate DEC_2 = LocalDate.of(2026, 12, 2);
    private static final LocalDate DEC_3 = LocalDate.of(2026, 12, 3);

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    /** Dec 1: 2 sales (400.00 + 50.00 tax). Dec 3: 1 sale (242.76 + 28.85 tax). Fees: Dec 1 12.34 + 0.66, Dec 2 5.00. Refunds: Dec 2 20.00 + 10.00. */
    private static DashboardSource sample() {
        return new DashboardSource() {
            @Override
            public List<SalesDay> salesByDay(LocalDate from, LocalDate to) {
                return List.of(new SalesDay(DEC_1, 2, d("400.00"), d("50.00")),
                        new SalesDay(DEC_3, 1, d("242.76"), d("28.85")));
            }

            @Override
            public List<Stay> staysOverlapping(LocalDate from, LocalDate to) {
                return List.of(
                        new Stay("a", LocalDate.of(2026, 11, 28), DEC_2),   // guest A, Nov 28 - Dec 2
                        new Stay("b", DEC_1, DEC_3),                         // guest B, Dec 1 - Dec 3
                        new Stay("a", DEC_3, LocalDate.of(2026, 12, 4)),     // guest A again, Dec 3 - Dec 4
                        new Stay("c", DEC_3, LocalDate.of(2026, 12, 5)));    // guest C, Dec 3 - Dec 5
            }

            @Override
            public List<FeeDay> feesByDay(LocalDate from, LocalDate to) {
                return List.of(new FeeDay(DEC_1, d("12.34")), new FeeDay(DEC_1, d("0.66")), new FeeDay(DEC_2, d("5.00")));
            }

            @Override
            public List<RefundDay> refundsByDay(LocalDate from, LocalDate to) {
                return List.of(new RefundDay(DEC_2, d("20.00")), new RefundDay(DEC_2, d("10.00")));
            }
        };
    }

    @Test
    void everyTotalIsWorkedOutFromTheSample() {
        DashboardResponse r = new DashboardService(sample()).dashboard(DEC_1, DEC_3);

        assertThat(r.guestCount()).isEqualTo(3);                              // A, B, C: A's two stays count once
        assertThat(r.salesCount()).isEqualTo(3);                              // 2 + 0 + 1
        assertThat(r.revenueExclTax()).isEqualTo(d("642.76"));                // 400.00 + 242.76
        assertThat(r.taxCollected()).isEqualTo(d("78.85"));                   // 50.00 + 28.85
        assertThat(r.refunds()).isEqualTo(d("-30.00"));                       // negative revenue
        assertThat(r.revenueInclTax()).isEqualTo(d("691.61"));                // 642.76 + 78.85 - 30.00
        assertThat(r.expenditure()).isEqualTo(d("18.00"));                    // 12.34 + 0.66 + 5.00
        assertThat(r.expenditureLabel()).isEqualTo("Processing fees");
        assertThat(r.netSales()).isEqualTo(d("594.76"));                      // 642.76 - 18.00 - 30.00
        assertThat(r.currency()).isEqualTo("USD");
        assertThat(r.from()).isEqualTo(DEC_1);
        assertThat(r.to()).isEqualTo(DEC_3);
    }

    @Test
    void theDailyBreakdownHasEveryDayAndEveryFigure() {
        DashboardResponse r = new DashboardService(sample()).dashboard(DEC_1, DEC_3);

        assertThat(r.daily()).hasSize(3);
        // Dec 1: A and B in house; 2 sales; fees 12.34 + 0.66 = 13.00
        assertThat(r.daily().get(0)).isEqualTo(new DashboardResponse.Day(DEC_1, 2, 2,
                d("400.00"), d("50.00"), d("0.00"), d("450.00"), d("13.00"), d("387.00")));
        // Dec 2: A (until Dec 2) and B; nothing sold; fees 5.00 and 30.00 refunded, so the day is negative
        assertThat(r.daily().get(1)).isEqualTo(new DashboardResponse.Day(DEC_2, 2, 0,
                d("0.00"), d("0.00"), d("-30.00"), d("-30.00"), d("5.00"), d("-35.00")));
        // Dec 3: B (until Dec 3), A's second stay and C; 1 sale; no fees
        assertThat(r.daily().get(2)).isEqualTo(new DashboardResponse.Day(DEC_3, 3, 1,
                d("242.76"), d("28.85"), d("0.00"), d("271.61"), d("0.00"), d("242.76")));
    }

    @Test
    void anEmptyRangeIsAllZeros_notMissing() {
        DashboardSource empty = new DashboardSource() {
            public List<SalesDay> salesByDay(LocalDate from, LocalDate to) { return List.of(); }
            public List<Stay> staysOverlapping(LocalDate from, LocalDate to) { return List.of(); }
            public List<FeeDay> feesByDay(LocalDate from, LocalDate to) { return List.of(); }
            public List<RefundDay> refundsByDay(LocalDate from, LocalDate to) { return List.of(); }
        };

        DashboardResponse r = new DashboardService(empty).dashboard(DEC_1, DEC_2);

        assertThat(r.guestCount()).isZero();
        assertThat(r.salesCount()).isZero();
        assertThat(r.revenueInclTax()).isEqualTo(d("0.00"));
        assertThat(r.netSales()).isEqualTo(d("0.00"));
        assertThat(r.daily()).hasSize(2);
    }

    @Test
    void aSingleDayIsAValidRange() {
        assertThatCode(() -> new DashboardService(sample()).dashboard(DEC_2, DEC_2)).doesNotThrowAnyException();
        assertThat(new DashboardService(sample()).dashboard(DEC_2, DEC_2).daily()).hasSize(1);
    }

    @Test
    void fromAfterTo_isRejected() {
        assertThatThrownBy(() -> new DashboardService(sample()).dashboard(DEC_3, DEC_1))
                .isInstanceOf(InvalidDateRangeException.class)
                .hasMessageContaining("'from' must not be after 'to'");
    }

    @Test
    void aRangeOf366DaysIsAllowedAnd367IsNot() {
        LocalDate start = LocalDate.of(2028, 1, 1);               // 2028 is a leap year: Jan 1 - Dec 31 is 366 days
        assertThatCode(() -> new DashboardService(sample()).dashboard(start, LocalDate.of(2028, 12, 31)))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> new DashboardService(sample()).dashboard(start, LocalDate.of(2029, 1, 1)))
                .isInstanceOf(InvalidDateRangeException.class)
                .hasMessageContaining("at most 366 days");
    }
}
