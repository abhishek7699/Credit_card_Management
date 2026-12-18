package com.creditcard.transaction.api.kafka;

import com.creditcard.transaction.service.IdempotencyService;
import com.creditcard.transaction.service.InvalidTransactionStateException;
import com.creditcard.transaction.service.TransactionNotFoundException;
import com.creditcard.transaction.service.TransactionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Fraud blocking: a {@code fraud.alert.raised} event voids the payment while it is still AUTHORIZED or
 * still PENDING (fraud-detection runs alongside authorization, so the alert can win the race; a voided
 * PENDING payment can never become AUTHORIZED). A payment that is already settled, declined or failed is
 * left alone: {@link TransactionService#voidTransaction} refuses it and this listener just logs that. The
 * event is handled once (processed_events), and the void itself is idempotent.
 */
@Component
public class FraudAlertListener {

    public static final String TOPIC = "fraud.alert.raised";

    private static final Logger log = LoggerFactory.getLogger(FraudAlertListener.class);

    private final TransactionService transactionService;
    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;

    public FraudAlertListener(TransactionService transactionService, IdempotencyService idempotencyService,
                              ObjectMapper objectMapper) {
        this.transactionService = transactionService;
        this.idempotencyService = idempotencyService;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = TOPIC, containerFactory = "rawListenerContainerFactory")
    public void onFraudAlert(String message, Acknowledgment ack) {
        try {
            JsonNode json = objectMapper.readTree(message);
            String eventId = json.path("eventId").asText("");
            String transactionId = json.path("transactionId").asText("");
            if (eventId.isEmpty() || transactionId.isEmpty()) {
                log.warn("Fraud alert without eventId or transactionId; ignored");
                return;
            }
            idempotencyService.recordAndExecute("tx:FraudAlertRaised:" + eventId, () -> voidIfAuthorized(transactionId));
        } catch (Exception e) {
            log.warn("Unreadable fraud alert ignored: {}", e.getClass().getSimpleName());
        } finally {
            ack.acknowledge();
        }
    }

    private void voidIfAuthorized(String transactionId) {
        try {
            transactionService.voidTransaction(UUID.fromString(transactionId), TransactionService.REASON_FRAUD);
            log.info("Fraud alert voided transaction {}", transactionId);
        } catch (InvalidTransactionStateException e) {
            log.info("Fraud alert for transaction {} not applied: {}", transactionId, e.getMessage());
        } catch (TransactionNotFoundException | IllegalArgumentException e) {
            log.warn("Fraud alert for unknown transaction {}", transactionId);
        }
    }
}
