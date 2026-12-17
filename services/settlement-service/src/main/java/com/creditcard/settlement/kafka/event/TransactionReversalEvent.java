package com.creditcard.settlement.kafka.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Inbound event on {@code transaction.voided} and {@code transaction.refunded} (published by transaction-service). */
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
        private UUID transactionId;
        private String merchantId;
        private String cardToken;
        private String maskedCardNumber;
        private BigDecimal amount;
        private String currencyCode;
        private Instant authorizedAt;

        public Payload() {}

        public UUID getTransactionId() { return transactionId; }
        public void setTransactionId(UUID transactionId) { this.transactionId = transactionId; }

        public String getMerchantId() { return merchantId; }
        public void setMerchantId(String merchantId) { this.merchantId = merchantId; }

        public String getCardToken() { return cardToken; }
        public void setCardToken(String cardToken) { this.cardToken = cardToken; }

        public String getMaskedCardNumber() { return maskedCardNumber; }
        public void setMaskedCardNumber(String maskedCardNumber) { this.maskedCardNumber = maskedCardNumber; }

        public BigDecimal getAmount() { return amount; }
        public void setAmount(BigDecimal amount) { this.amount = amount; }

        public String getCurrencyCode() { return currencyCode; }
        public void setCurrencyCode(String currencyCode) { this.currencyCode = currencyCode; }

        public Instant getAuthorizedAt() { return authorizedAt; }
        public void setAuthorizedAt(Instant authorizedAt) { this.authorizedAt = authorizedAt; }
    }
}
