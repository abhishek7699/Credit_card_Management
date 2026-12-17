package com.creditcard.settlement.kafka;

import com.creditcard.settlement.domain.SettlementTransaction;
import com.creditcard.settlement.kafka.event.TransactionReversalEvent;
import com.creditcard.settlement.repository.ProcessedEventRepository;
import com.creditcard.settlement.repository.SettlementTransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

/**
 * Keeps settlement's rows in step with voids and refunds.
 *
 * <ul>
 *   <li>{@code transaction.voided}: an AUTHORIZED row becomes VOIDED, so the batch (which reads only
 *       AUTHORIZED rows) skips it. If the void arrives before the {@code transaction.authorized} event
 *       (different topics, no order), a VOIDED row is written up front, and the later authorized event
 *       leaves it alone.</li>
 *   <li>{@code transaction.refunded}: a SETTLED row becomes REFUNDED.</li>
 * </ul>
 * Each event is applied once (processed_events).
 */
@Component
public class TransactionReversalListener {

    private static final Logger log = LoggerFactory.getLogger(TransactionReversalListener.class);

    private final ProcessedEventRepository processedEventRepository;
    private final SettlementTransactionRepository txRepository;

    public TransactionReversalListener(ProcessedEventRepository processedEventRepository,
                                       SettlementTransactionRepository txRepository) {
        this.processedEventRepository = processedEventRepository;
        this.txRepository = txRepository;
    }

    @KafkaListener(topics = "transaction.voided", containerFactory = "reversalContainerFactory",
            groupId = "${spring.kafka.consumer.group-id}")
    public void onVoided(TransactionReversalEvent event, Acknowledgment ack) {
        try {
            if (!firstDelivery("settlement:TransactionVoided:", event)) {
                return;
            }
            TransactionReversalEvent.Payload payload = event.getPayload();
            if (txRepository.markVoided(payload.getTransactionId()) == 1) {
                return;
            }
            if (!txRepository.existsById(payload.getTransactionId()) && payload.getMerchantId() != null) {
                txRepository.save(voidedRow(payload));
                log.info("Void arrived before authorization for {}: recorded as VOIDED", payload.getTransactionId());
            }
        } finally {
            ack.acknowledge();
        }
    }

    @KafkaListener(topics = "transaction.refunded", containerFactory = "reversalContainerFactory",
            groupId = "${spring.kafka.consumer.group-id}")
    public void onRefunded(TransactionReversalEvent event, Acknowledgment ack) {
        try {
            if (!firstDelivery("settlement:TransactionRefunded:", event)) {
                return;
            }
            UUID id = event.getPayload().getTransactionId();
            if (txRepository.markRefunded(id, Instant.now()) == 0) {
                log.warn("Refund for {} found no SETTLED row", id);
            }
        } finally {
            ack.acknowledge();
        }
    }

    /** True for a valid event not seen before. */
    private boolean firstDelivery(String keyPrefix, TransactionReversalEvent event) {
        if (event == null || event.getEventId() == null || event.getPayload() == null
                || event.getPayload().getTransactionId() == null) {
            log.warn("Discarding invalid transaction reversal record");
            return false;
        }
        return processedEventRepository.insertIfAbsent(keyPrefix + event.getEventId()) == 1;
    }

    private static SettlementTransaction voidedRow(TransactionReversalEvent.Payload payload) {
        SettlementTransaction tx = new SettlementTransaction();
        tx.setTransactionId(payload.getTransactionId());
        tx.setMerchantId(payload.getMerchantId());
        tx.setCardToken(payload.getCardToken());
        tx.setMaskedCardNumber(payload.getMaskedCardNumber());
        tx.setAmount(payload.getAmount());
        tx.setCurrencyCode(payload.getCurrencyCode() != null ? payload.getCurrencyCode() : "USD");
        tx.setAuthorizedAt(payload.getAuthorizedAt() != null ? payload.getAuthorizedAt() : Instant.now());
        tx.setStatus("VOIDED");
        return tx;
    }
}
