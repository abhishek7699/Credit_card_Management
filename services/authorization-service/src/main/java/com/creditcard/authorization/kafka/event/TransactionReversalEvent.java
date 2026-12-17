package com.creditcard.authorization.kafka.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.UUID;

/**
 * Inbound event on {@code transaction.voided} and {@code transaction.refunded}, published by
 * transaction-service. Authorization needs only the transaction id and card token to give the credit back.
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
        private UUID transactionId;
        private String cardToken;

        public Payload() {}

        public UUID getTransactionId() { return transactionId; }
        public void setTransactionId(UUID transactionId) { this.transactionId = transactionId; }

        public String getCardToken() { return cardToken; }
        public void setCardToken(String cardToken) { this.cardToken = cardToken; }
    }
}
