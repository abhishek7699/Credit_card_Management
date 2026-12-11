package com.creditcard.booking.service;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * The charge lines on a bill: a cost code, a description and (for all but the room line) a rate.
 * Bound from {@code billing.*} in application.yml; the defaults here match it, so a plain
 * {@code new BillingProperties()} is the standard configuration.
 */
@Component
@ConfigurationProperties(prefix = "billing")
public class BillingProperties {

    private Line room = new Line("ROOM", "Room charge", null);
    private Line serviceFee = new Line("SVC", "Service fee", new BigDecimal("0.02"));
    private Line salesTax = new Line("TAX_SALES", "Sales tax", new BigDecimal("0.06"));
    private Line occupancyTax = new Line("TAX_OCC", "Occupancy tax", new BigDecimal("0.06"));

    public Line getRoom() { return room; }
    public void setRoom(Line room) { this.room = room; }

    public Line getServiceFee() { return serviceFee; }
    public void setServiceFee(Line serviceFee) { this.serviceFee = serviceFee; }

    public Line getSalesTax() { return salesTax; }
    public void setSalesTax(Line salesTax) { this.salesTax = salesTax; }

    public Line getOccupancyTax() { return occupancyTax; }
    public void setOccupancyTax(Line occupancyTax) { this.occupancyTax = occupancyTax; }

    public static class Line {
        private String code;
        private String description;
        private BigDecimal rate;

        public Line() {}

        public Line(String code, String description, BigDecimal rate) {
            this.code = code;
            this.description = description;
            this.rate = rate;
        }

        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }

        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }

        public BigDecimal getRate() { return rate; }
        public void setRate(BigDecimal rate) { this.rate = rate; }
    }
}
