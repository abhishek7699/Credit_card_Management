package com.creditcard.transaction.api.kafka;

import com.creditcard.transaction.service.IdempotencyService;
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
 * Settlement's {@code transaction.settled} event moves the payment AUTHORIZED→SETTLED, which is what makes
 * a refund possible (and a void impossible). A payment voided before the event arrives stays VOIDED.
 */
@Component
public class TransactionSettledListener {

    public static final String TOPIC = "transaction.settled";

    private static final Logger log = LoggerFactory.getLogger(TransactionSettledListener.class);

    private final TransactionService transactionService;
    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;

    public TransactionSettledListener(TransactionService transactionService, IdempotencyService idempotencyService,
                                      ObjectMapper objectMapper) {
        this.transactionService = transactionService;
        this.idempotencyService = idempotencyService;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = TOPIC, containerFactory = "rawListenerContainerFactory")
    public void onSettled(String message, Acknowledgment ack) {
        try {
            JsonNode json = objectMapper.readTree(message);
            String eventId = json.path("eventId").asText("");
            String transactionId = json.path("payload").path("transactionId").asText("");
            if (eventId.isEmpty() || transactionId.isEmpty()) {
                log.warn("Settled event without eventId or transactionId; ignored");
                return;
            }
            idempotencyService.recordAndExecute("tx:TransactionSettled:" + eventId, () -> {
                boolean changed = transactionService.markSettled(UUID.fromString(transactionId));
                if (!changed) {
                    log.info("Transaction {} was not AUTHORIZED when settlement reported it; status unchanged", transactionId);
                }
            });
        } catch (Exception e) {
            log.warn("Unreadable settled event ignored: {}", e.getClass().getSimpleName());
        } finally {
            ack.acknowledge();
        }
    }
}
