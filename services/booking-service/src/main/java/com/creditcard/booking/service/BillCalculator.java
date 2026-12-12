package com.creditcard.booking.service;

import com.creditcard.booking.domain.Charge;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * The one place a bill's money is worked out (BigDecimal throughout, no floating point). Each line is
 * rounded HALF_UP to 2 decimals on its own, and later lines are computed from the rounded earlier ones,
 * so what is printed always adds up:
 * <pre>
 *   ROOM       = the stay's room charge
 *   SVC        = round(rate x ROOM)
 *   TAX_SALES  = round(rate x (ROOM + SVC + extras))   extras are taxable
 *   TAX_OCC    = round(rate x ROOM)                    occupancy tax is on the room only
 *   extras     = each charge added during the stay (each rounded on its own)
 *   subtotal   = ROOM + SVC + extras          totalTax = TAX_SALES + TAX_OCC
 *   grandTotal = subtotal + totalTax          (this is what is charged)
 * </pre>
 */
@Component
public class BillCalculator {

    private static final int SCALE = 2;
    private static final RoundingMode ROUNDING = RoundingMode.HALF_UP;

    private final BillingProperties properties;

    public BillCalculator(BillingProperties properties) {
        this.properties = properties;
    }

    public Bill calculate(BigDecimal roomCharge, List<Charge> extras) {
        BigDecimal room = money(roomCharge);
        BigDecimal serviceFee = of(room, properties.getServiceFee());
        BigDecimal occupancyTax = of(room, properties.getOccupancyTax());

        List<BillLine> lines = new ArrayList<>();
        lines.add(new BillLine(properties.getRoom().getCode(), properties.getRoom().getDescription(), room, false));
        lines.add(new BillLine(properties.getServiceFee().getCode(), properties.getServiceFee().getDescription(),
                serviceFee, false));
        BigDecimal subtotal = room.add(serviceFee);
        for (Charge extra : extras) {
            BigDecimal amount = money(extra.getAmount());
            lines.add(new BillLine("EXTRA_" + extra.getType().name(), extra.getDescription(), amount, false));
            subtotal = subtotal.add(amount);
        }
        BigDecimal salesTax = of(subtotal, properties.getSalesTax());   // subtotal = room + service fee + extras
        lines.add(new BillLine(properties.getSalesTax().getCode(), properties.getSalesTax().getDescription(),
                salesTax, true));
        lines.add(new BillLine(properties.getOccupancyTax().getCode(), properties.getOccupancyTax().getDescription(),
                occupancyTax, true));

        BigDecimal totalTax = salesTax.add(occupancyTax);
        return new Bill(List.copyOf(lines), subtotal, totalTax, subtotal.add(totalTax));
    }

    private static BigDecimal of(BigDecimal base, BillingProperties.Line line) {
        return base.multiply(line.getRate()).setScale(SCALE, ROUNDING);
    }

    private static BigDecimal money(BigDecimal amount) {
        return amount.setScale(SCALE, ROUNDING);
    }
}
