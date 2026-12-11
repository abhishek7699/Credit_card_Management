package com.creditcard.booking.service;

import com.creditcard.booking.domain.Charge;
import com.creditcard.booking.domain.ChargeType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BillCalculatorTest {

    private final BillCalculator calculator = new BillCalculator(new BillingProperties());

    private static Charge extra(ChargeType type, String description, String amount) {
        Charge charge = new Charge();
        charge.setType(type);
        charge.setDescription(description);
        charge.setAmount(new BigDecimal(amount));
        return charge;
    }

    private static BigDecimal amountOf(Bill bill, String costCode) {
        return bill.lines().stream().filter(l -> l.costCode().equals(costCode)).findFirst().orElseThrow().amount();
    }

    /** Stay 1: 2 nights at 119.00, plus a minibar charge. Every figure divides evenly or rounds cleanly. */
    @Test
    void stayWithAnExtra_itemizesEveryLineAndTotalsThem() {
        Bill bill = calculator.calculate(new BigDecimal("238.00"),
                List.of(extra(ChargeType.MINIBAR, "Minibar", "24.50")));

        assertThat(bill.lines()).extracting(BillLine::costCode)
                .containsExactly("ROOM", "SVC", "EXTRA_MINIBAR", "TAX_SALES", "TAX_OCC");
        assertThat(amountOf(bill, "ROOM")).isEqualTo(new BigDecimal("238.00"));
        assertThat(amountOf(bill, "SVC")).isEqualTo(new BigDecimal("4.76"));              // 2% of 238.00 = 4.76
        assertThat(amountOf(bill, "EXTRA_MINIBAR")).isEqualTo(new BigDecimal("24.50"));   // untaxed
        assertThat(amountOf(bill, "TAX_SALES")).isEqualTo(new BigDecimal("14.57"));       // 6% of 242.76 = 14.5656 -> 14.57
        assertThat(amountOf(bill, "TAX_OCC")).isEqualTo(new BigDecimal("14.28"));         // 6% of 238.00 = 14.28
        assertThat(bill.subtotal()).isEqualTo(new BigDecimal("267.26"));                  // 238.00 + 4.76 + 24.50
        assertThat(bill.totalTax()).isEqualTo(new BigDecimal("28.85"));                   // 14.57 + 14.28
        assertThat(bill.grandTotal()).isEqualTo(new BigDecimal("296.11"));
    }

    /** Stay 2: a room charge that lands exactly on a half cent for two lines, so HALF_UP is what decides them. */
    @Test
    void halfCentsRoundUp_perLine() {
        Bill bill = calculator.calculate(new BigDecimal("125.25"), List.of());

        assertThat(amountOf(bill, "SVC")).isEqualTo(new BigDecimal("2.51"));        // 2.505 -> 2.51 (HALF_UP)
        assertThat(amountOf(bill, "TAX_OCC")).isEqualTo(new BigDecimal("7.52"));    // 7.515 -> 7.52 (HALF_UP)
        assertThat(amountOf(bill, "TAX_SALES")).isEqualTo(new BigDecimal("7.67"));  // 6% of (125.25 + 2.51) = 7.6656 -> 7.67
        assertThat(bill.subtotal()).isEqualTo(new BigDecimal("127.76"));
        assertThat(bill.totalTax()).isEqualTo(new BigDecimal("15.19"));
        assertThat(bill.grandTotal()).isEqualTo(new BigDecimal("142.95"));
    }

    @Test
    void theGrandTotalIsExactlyTheSumOfTheLinesAsPrinted() {
        Bill bill = calculator.calculate(new BigDecimal("387.00"), List.of(
                extra(ChargeType.ROOM_SERVICE, "Dinner", "33.33"), extra(ChargeType.LAUNDRY, "Shirts", "9.99")));

        BigDecimal sumOfLines = bill.lines().stream().map(BillLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(sumOfLines).isEqualTo(bill.grandTotal());
        assertThat(bill.lines()).allSatisfy(l -> assertThat(l.amount().scale()).isEqualTo(2));
        assertThat(bill.grandTotal().scale()).isEqualTo(2);
    }

    @Test
    void onlyTheTwoTaxLinesAreMarkedAsTax() {
        Bill bill = calculator.calculate(new BigDecimal("100.00"), List.of(extra(ChargeType.OTHER, "Parking", "10.00")));

        assertThat(bill.lines().stream().filter(BillLine::tax).map(BillLine::costCode))
                .containsExactly("TAX_SALES", "TAX_OCC");
    }

    @Test
    void ratesAndCodesComeFromConfiguration() {
        BillingProperties props = new BillingProperties();
        props.getServiceFee().setRate(new BigDecimal("0.10"));
        props.getSalesTax().setCode("TX1");
        props.getSalesTax().setRate(new BigDecimal("0.00"));
        BillCalculator custom = new BillCalculator(props);

        Bill bill = custom.calculate(new BigDecimal("100.00"), List.of());

        assertThat(amountOf(bill, "SVC")).isEqualTo(new BigDecimal("10.00"));
        assertThat(amountOf(bill, "TX1")).isEqualTo(new BigDecimal("0.00"));
        assertThat(bill.grandTotal()).isEqualTo(new BigDecimal("116.00"));   // 100 + 10 + 0 + 6.00 occupancy
    }

    @Test
    void aZeroRoomChargeWithNoExtrasIsAZeroBill() {
        Bill bill = calculator.calculate(BigDecimal.ZERO, List.of());

        assertThat(bill.grandTotal()).isEqualByComparingTo(BigDecimal.ZERO);
    }
}
