package com.creditcard.transaction.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Outbound event on {@code transaction.voided} (eventType TransactionVoided) and
 * {@code transaction.refunded} (TransactionRefunded). Consumed by authorization-service (gives the credit
 * back), settlement-service (skips or marks the row) and notification-service (emails the cardholder).
 * It carries everything those consumers need, so none has to call back.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class TransactionReversalEvent {

    private String eventId;
    private String eventType;
    private String sourceService;
    private String traceId;
    private Instant occurredAt;
    private Payload payload;

    public TransactionReversalEvent() {}

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }

    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }

    public String getSourceService() { return sourceService; }
    public void setSourceService(String sourceService) { this.sourceService = sourceService; }

    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }

    public Instant getOccurredAt() { return occurredAt; }
    public void setOccurredAt(Instant occurredAt) { this.occurredAt = occurredAt; }

    public Payload getPayload() { return payload; }
    public void setPayload(Payload payload) { this.payload = payload; }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Payload {
        private String transactionId;
        private String merchantId;
        private String cardToken;
        private String maskedCardNumber;
        private BigDecimal amount;
        private String currencyCode;
        /** Why: REQUESTED (a merchant or admin asked) or FRAUD (fraud-detection raised an alert). */
        private String reasonCode;
        private Instant authorizedAt;

        public Payload() {}

        public String getTransactionId() { return transactionId; }
        public void setTransactionId(String transactionId) { this.transactionId = transactionId; }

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

        public String getReasonCode() { return reasonCode; }
        public void setReasonCode(String reasonCode) { this.reasonCode = reasonCode; }

        public Instant getAuthorizedAt() { return authorizedAt; }
        public void setAuthorizedAt(Instant authorizedAt) { this.authorizedAt = authorizedAt; }
    }
}
