package com.creditcard.booking.service;

import com.creditcard.booking.domain.CheckoutBill;
import com.creditcard.booking.domain.CheckoutBillLine;
import com.creditcard.booking.repository.CheckoutBillLineRepository;
import com.creditcard.booking.repository.CheckoutBillRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Writes and reads the stored (itemized) bill of a stay. {@link #save} joins the caller's transaction, so a
 *  bill is committed together with the checkout attempt it is charged through. */
@Component
public class BillStore {

    private final CheckoutBillRepository bills;
    private final CheckoutBillLineRepository lines;

    public BillStore(CheckoutBillRepository bills, CheckoutBillLineRepository lines) {
        this.bills = bills;
        this.lines = lines;
    }

    /** {@code attemptId} is null for a zero-balance checkout, which has no payment attempt. */
    @Transactional
    public void save(UUID bookingId, UUID attemptId, Bill bill) {
        CheckoutBill header = new CheckoutBill();
        header.setBookingId(bookingId);
        header.setAttemptId(attemptId);
        header.setSubtotal(bill.subtotal());
        header.setTotalTax(bill.totalTax());
        header.setGrandTotal(bill.grandTotal());
        CheckoutBill saved = bills.save(header);

        List<CheckoutBillLine> rows = new ArrayList<>();
        int position = 0;
        for (BillLine line : bill.lines()) {
            CheckoutBillLine row = new CheckoutBillLine();
            row.setBillId(saved.getId());
            row.setPosition(position++);
            row.setCostCode(line.costCode());
            row.setDescription(line.description());
            row.setAmount(line.amount());
            row.setTax(line.tax());
            rows.add(row);
        }
        lines.saveAll(rows);
    }

    @Transactional(readOnly = true)
    public Optional<Bill> findPaidBill(UUID bookingId) {
        return bills.findPaidBillForBooking(bookingId).map(header -> {
            List<BillLine> items = lines.findByBillIdOrderByPositionAsc(header.getId()).stream()
                    .map(row -> new BillLine(row.getCostCode(), row.getDescription(), row.getAmount(), row.isTax()))
                    .toList();
            return new Bill(items, header.getSubtotal(), header.getTotalTax(), header.getGrandTotal());
        });
    }
}
