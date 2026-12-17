package com.creditcard.authorization.kafka;

import com.creditcard.authorization.kafka.event.TransactionReversalEvent;
import com.creditcard.authorization.service.ReversalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Consumes {@code transaction.voided} (releases the hold) and {@code transaction.refunded} (restores the
 * credit). The offset is committed only after the work commits, so a failure redelivers the event.
 */
@Component
public class TransactionReversalListener {

    private static final Logger log = LoggerFactory.getLogger(TransactionReversalListener.class);

    private final ReversalService reversalService;

    public TransactionReversalListener(ReversalService reversalService) {
        this.reversalService = reversalService;
    }

    @KafkaListener(topics = "transaction.voided", groupId = "${spring.kafka.consumer.group-id}",
            containerFactory = "reversalContainerFactory")
    public void onVoided(TransactionReversalEvent event, Acknowledgment ack) {
        if (valid(event)) {
            reversalService.onVoided(event.getEventId(), event.getPayload().getTransactionId(),
                    event.getPayload().getCardToken());
        }
        ack.acknowledge();
    }

    @KafkaListener(topics = "transaction.refunded", groupId = "${spring.kafka.consumer.group-id}",
            containerFactory = "reversalContainerFactory")
    public void onRefunded(TransactionReversalEvent event, Acknowledgment ack) {
        if (valid(event)) {
            reversalService.onRefunded(event.getEventId(), event.getPayload().getTransactionId(),
                    event.getPayload().getCardToken());
        }
        ack.acknowledge();
    }

    private static boolean valid(TransactionReversalEvent event) {
        boolean ok = event != null && event.getEventId() != null && event.getPayload() != null
                && event.getPayload().getTransactionId() != null && event.getPayload().getCardToken() != null;
        if (!ok) {
            log.warn("Discarding invalid transaction reversal record");
        }
        return ok;
    }
}
