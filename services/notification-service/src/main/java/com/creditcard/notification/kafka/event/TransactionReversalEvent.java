package com.creditcard.notification.kafka.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/**
 * Inbound event on {@code transaction.voided} (eventType TransactionVoided) and {@code transaction.refunded}
 * (TransactionRefunded), published by transaction-service. {@code reasonCode} is FRAUD for an automatic
 * void after a fraud alert and REQUESTED when a merchant or admin asked.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class TransactionReversalEvent {

    private String eventId;
    private String eventType;
    private Payload payload;

    public TransactionReversalEvent() {}

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }

    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }

    public Payload getPayload() { return payload; }
    public void setPayload(Payload payload) { this.payload = payload; }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Payload {
        private String transactionId;
        private String cardToken;
        private BigDecimal amount;
        private String currencyCode;
        private String reasonCode;

        public Payload() {}

        public String getTransactionId() { return transactionId; }
        public void setTransactionId(String transactionId) { this.transactionId = transactionId; }

        public String getCardToken() { return cardToken; }
        public void setCardToken(String cardToken) { this.cardToken = cardToken; }

        public BigDecimal getAmount() { return amount; }
        public void setAmount(BigDecimal amount) { this.amount = amount; }

        public String getCurrencyCode() { return currencyCode; }
        public void setCurrencyCode(String currencyCode) { this.currencyCode = currencyCode; }

        public String getReasonCode() { return reasonCode; }
        public void setReasonCode(String reasonCode) { this.reasonCode = reasonCode; }
    }
}
