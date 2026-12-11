package com.creditcard.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

/** One stored line of a {@link CheckoutBill}, in bill order ({@code position}, 0-based). */
@Entity
@Table(name = "checkout_bill_lines")
public class CheckoutBillLine {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id")
    private UUID id;

    @Column(name = "bill_id", nullable = false)
    private UUID billId;

    @Column(name = "position", nullable = false)
    private int position;

    @Column(name = "cost_code", nullable = false, length = 30)
    private String costCode;

    @Column(name = "description", nullable = false, length = 500)
    private String description;

    @Column(name = "amount", nullable = false)
    private BigDecimal amount;

    @Column(name = "is_tax", nullable = false)
    private boolean tax;

    public CheckoutBillLine() {}

    public UUID getId() { return id; }

    public UUID getBillId() { return billId; }
    public void setBillId(UUID billId) { this.billId = billId; }

    public int getPosition() { return position; }
    public void setPosition(int position) { this.position = position; }

    public String getCostCode() { return costCode; }
    public void setCostCode(String costCode) { this.costCode = costCode; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public boolean isTax() { return tax; }
    public void setTax(boolean tax) { this.tax = tax; }
}
