package com.creditcard.authorization.service;

import com.creditcard.authorization.domain.TimeoutMarker;
import com.creditcard.authorization.processor.PaymentProcessor;
import com.creditcard.authorization.processor.ProcessorDecision;
import com.creditcard.authorization.processor.ProcessorOutcome;
import com.creditcard.authorization.repository.TimeoutMarkerRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Gives credit back for a voided or refunded payment, always through the {@link PaymentProcessor}. Each
 * event is handled once (processed_events), and the processor calls are themselves safe to repeat.
 */
@Service
public class ReversalService {

    private static final Logger log = LoggerFactory.getLogger(ReversalService.class);

    private final IdempotencyService idempotencyService;
    private final PaymentProcessor paymentProcessor;
    private final TimeoutMarkerRepository timeoutMarkerRepository;

    public ReversalService(IdempotencyService idempotencyService, PaymentProcessor paymentProcessor,
                           TimeoutMarkerRepository timeoutMarkerRepository) {
        this.idempotencyService = idempotencyService;
        this.paymentProcessor = paymentProcessor;
        this.timeoutMarkerRepository = timeoutMarkerRepository;
    }

    /**
     * {@code transaction.voided}: release the hold placed at authorization. A payment voided while still
     * PENDING (a fraud alert that beat authorization) may have no authorization yet: the same marker the
     * timeout path writes is left, so a late authorization is skipped and takes no credit. The processor
     * serializes this with authorization on the card row, so one of the two always sees the other.
     */
    @Transactional
    public void onVoided(String eventId, UUID transactionId, String paymentToken) {
        if (idempotencyService.isDuplicate(idempotencyService.buildKey("TransactionVoided", eventId))) {
            log.info("Skipping duplicate transaction.voided eventId={} txId={}", eventId, transactionId);
            return;
        }
        ProcessorDecision decision = paymentProcessor.releaseHold(transactionId, paymentToken);
        if (decision.getOutcome() == ProcessorOutcome.NO_AUTHORIZATION && !timeoutMarkerRepository.existsById(transactionId)) {
            timeoutMarkerRepository.save(new TimeoutMarker(transactionId));
            log.info("Void of txId={} arrived before any authorization: marker set, a late authorization is skipped",
                    transactionId);
            return;
        }
        log.info("Void of txId={}: {}", transactionId, decision.getOutcome());
    }

    /** {@code transaction.refunded}: restore the full amount. */
    @Transactional
    public void onRefunded(String eventId, UUID transactionId, String paymentToken) {
        if (idempotencyService.isDuplicate(idempotencyService.buildKey("TransactionRefunded", eventId))) {
            log.info("Skipping duplicate transaction.refunded eventId={} txId={}", eventId, transactionId);
            return;
        }
        ProcessorDecision decision = paymentProcessor.refund(transactionId, paymentToken);
        if (decision.getOutcome() == ProcessorOutcome.REFUND_REJECTED) {
            log.error("Processor rejected the refund of txId={}: {}", transactionId, decision.getReasonCode());
            return;
        }
        log.info("Refund of txId={}: {}", transactionId, decision.getOutcome());
    }
}
