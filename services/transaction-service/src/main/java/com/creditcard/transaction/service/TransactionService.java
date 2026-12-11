package com.creditcard.transaction.service;

import com.creditcard.transaction.domain.Transaction;
import com.creditcard.transaction.domain.TransactionStatus;
import com.creditcard.transaction.event.StatusUpdateEvent;
import com.creditcard.transaction.event.TransactionAuthorizedEvent;
import com.creditcard.transaction.event.TransactionInitiatedEvent;
import com.creditcard.transaction.event.TransactionTimedOutEvent;
import com.creditcard.transaction.repository.TransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class TransactionService {

    private static final Logger log = LoggerFactory.getLogger(TransactionService.class);
    private static final String TOPIC_TRANSACTION_INITIATED = "transaction.initiated";
    public static final String TOPIC_STATUS_UPDATED = "transaction.status.updated";
    public static final String TOPIC_TRANSACTION_AUTHORIZED = "transaction.authorized";
    public static final String TOPIC_TRANSACTION_TIMED_OUT = "transaction.timed_out";
    private static final String EVENT_TYPE_AUTHORIZED = "TransactionAuthorized";
    private static final String REASON_TIMEOUT = "TIMEOUT";
    private static final String SOURCE_SERVICE = "transaction-service";

    private final TokenizationService tokenizationService;
    private final TransactionRepository transactionRepository;
    private final KafkaTemplate<String, TransactionInitiatedEvent> kafkaTemplate;
    private final OutboxService outboxService;
    private final IdempotencyKeyService idempotencyKeyService;

    public TransactionService(
            TokenizationService tokenizationService,
            TransactionRepository transactionRepository,
            KafkaTemplate<String, TransactionInitiatedEvent> kafkaTemplate,
            OutboxService outboxService,
            IdempotencyKeyService idempotencyKeyService) {
        this.tokenizationService = tokenizationService;
        this.transactionRepository = transactionRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.outboxService = outboxService;
        this.idempotencyKeyService = idempotencyKeyService;
    }

    /**
     * InitiateTransaction with optional request idempotency. A null key behaves exactly like
     * the un-keyed method. On replay, tokenization and the Kafka event are skipped.
     */
    @Transactional
    public IdempotencyKeyService.StoredResult initiateTransaction(
            String idempotencyKey, String rawCardNumber, String cardholderName,
            BigDecimal amount, String currencyCode, String merchantId) {
        return initiateTransaction(idempotencyKey, rawCardNumber, cardholderName, amount, currencyCode, merchantId, null);
    }

    /**
     * @param cardValidationReference our reference id for the Mastercard Account Validation call that cleared this
     *                                card, or null when the card was not checked. Stored as is; never card data.
     */
    public IdempotencyKeyService.StoredResult initiateTransaction(
            String idempotencyKey, String rawCardNumber, String cardholderName,
            BigDecimal amount, String currencyCode, String merchantId, String cardValidationReference) {
        return idempotencyKeyService.executeOnce(idempotencyKey, () -> new IdempotencyKeyService.StoredResult(
                initiateTransaction(rawCardNumber, cardholderName, amount, currencyCode, merchantId, cardValidationReference),
                TransactionStatus.PENDING.name()));
    }

    @Transactional
    public UUID initiateTransaction(String rawCardNumber, String cardholderName, BigDecimal amount, String currencyCode, String merchantId) {
        return initiateTransaction(rawCardNumber, cardholderName, amount, currencyCode, merchantId, null);
    }

    @Transactional
    public UUID initiateTransaction(String rawCardNumber, String cardholderName, BigDecimal amount, String currencyCode,
                                    String merchantId, String cardValidationReference) {
        // Tokenize raw PAN via Vault — raw PAN reference is dropped after this call
        TokenResult tokenResult = tokenizationService.tokenize(rawCardNumber);

        Transaction tx = new Transaction();
        tx.setCardToken(tokenResult.getToken());
        tx.setMaskedCardNumber(tokenResult.getMaskedCardNumber());
        tx.setCardholderName(cardholderName);
        tx.setAmount(amount);
        tx.setCurrencyCode(currencyCode);
        tx.setMerchantId(merchantId.isBlank() ? null : merchantId);
        tx.setCardValidationReference(cardValidationReference);
        tx.setStatus(TransactionStatus.PENDING);

        Transaction saved = transactionRepository.save(tx);

        TransactionInitiatedEvent event = buildInitiatedEvent(saved);
        kafkaTemplate.send(TOPIC_TRANSACTION_INITIATED, saved.getId().toString(), event);

        return saved.getId();
    }

    /**
     * Applies authorization's raw decision (013 option A). The state change is a conditional
     * update from PENDING, so a late result never overwrites a terminal state (including one
     * set by the timeout sweep). Only the update that wins writes the final outcome to the
     * outbox, in the same DB transaction, so it is published exactly once.
     */
    @Transactional
    public void applyAuthorizationResult(String transactionId, String outcome, String reasonCode) {
        UUID id = UUID.fromString(transactionId);
        TransactionStatus target = finalStatusFor(outcome);
        if (target == null) {
            log.warn("Unknown authorization outcome '{}' for transaction {}; ignored", outcome, id);
            return;
        }
        Optional<Transaction> current = transactionRepository.findById(id);
        if (current.isEmpty()) {
            log.warn("Authorization result for unknown transaction {}; ignored", id);
            return;
        }
        Transaction tx = current.get();
        String eventType = eventTypeFor(target);
        StatusUpdateEvent event = finalEvent(eventType, tx, target, reasonCode);

        int updated = transactionRepository.transitionStatus(id, TransactionStatus.PENDING, target, Instant.now());
        if (updated == 1) {
            outboxService.append(TOPIC_STATUS_UPDATED, stableEventId(id, TOPIC_STATUS_UPDATED, eventType),
                    id.toString(), eventType, event);
            if (target == TransactionStatus.AUTHORIZED) {
                outboxService.append(TOPIC_TRANSACTION_AUTHORIZED,
                        stableEventId(id, TOPIC_TRANSACTION_AUTHORIZED, EVENT_TYPE_AUTHORIZED),
                        id.toString(), EVENT_TYPE_AUTHORIZED, authorizedEvent(tx));
            }
        }
    }

    /**
     * Stable across relay replays. Derived from the transaction, the topic and the event type, so two
     * events for the same transaction on different topics (both "TransactionAuthorized") never share an
     * outbox primary key.
     */
    public static UUID stableEventId(UUID transactionId, String topic, String eventType) {
        return UUID.nameUUIDFromBytes((transactionId + ":" + topic + ":" + eventType).getBytes(StandardCharsets.UTF_8));
    }

    static TransactionStatus finalStatusFor(String outcome) {
        if (outcome == null) {
            return null;
        }
        return switch (outcome) {
            case "AUTHORIZED" -> TransactionStatus.AUTHORIZED;
            case "DECLINED" -> TransactionStatus.DECLINED;
            case "FAILED" -> TransactionStatus.FAILED;
            default -> null;
        };
    }

    static String eventTypeFor(TransactionStatus status) {
        return switch (status) {
            case AUTHORIZED -> "TransactionAuthorized";
            case DECLINED -> "TransactionDeclined";
            case FAILED -> "TransactionFailed";
            default -> throw new IllegalArgumentException("not a final status: " + status);
        };
    }

    private StatusUpdateEvent finalEvent(String eventType, Transaction tx, TransactionStatus target, String reasonCode) {
        StatusUpdateEvent.Payload payload = new StatusUpdateEvent.Payload();
        payload.setTransactionId(tx.getId().toString());
        payload.setCardToken(tx.getCardToken());
        payload.setOutcome(target.name());
        payload.setReasonCode(reasonCode);

        StatusUpdateEvent event = new StatusUpdateEvent();
        event.setEventId(stableEventId(tx.getId(), TOPIC_STATUS_UPDATED, eventType).toString());
        event.setEventType(eventType);
        event.setSourceService(SOURCE_SERVICE);
        event.setTraceId(MDC.get("traceId"));
        event.setOccurredAt(Instant.now());
        event.setPayload(payload);
        return event;
    }

    private TransactionAuthorizedEvent authorizedEvent(Transaction tx) {
        Instant now = Instant.now();
        TransactionAuthorizedEvent.Payload payload = new TransactionAuthorizedEvent.Payload();
        payload.setTransactionId(tx.getId().toString());
        payload.setMerchantId(tx.getMerchantId());
        payload.setCardToken(tx.getCardToken());
        payload.setMaskedCardNumber(tx.getMaskedCardNumber());
        payload.setAmount(tx.getAmount());
        payload.setCurrencyCode(tx.getCurrencyCode());
        payload.setAuthorizedAt(now);

        TransactionAuthorizedEvent event = new TransactionAuthorizedEvent();
        event.setEventId(stableEventId(tx.getId(), TOPIC_TRANSACTION_AUTHORIZED, EVENT_TYPE_AUTHORIZED).toString());
        event.setEventType(EVENT_TYPE_AUTHORIZED);
        event.setSourceService(SOURCE_SERVICE);
        event.setTraceId(MDC.get("traceId"));
        event.setOccurredAt(now);
        event.setPayload(payload);
        return event;
    }

    /**
     * PENDING sweep (013). Times out one transaction: the conditional PENDING→FAILED(TIMEOUT) update is
     * the only thing that can win, so a late authorization result for the same transaction is ignored
     * afterwards. The winning update writes the FAILED outcome and {@code transaction.timed_out} to the
     * outbox in the same DB transaction. Returns false when another actor already changed the row.
     */
    @Transactional
    public boolean timeOutPending(UUID id, Instant now) {
        if (transactionRepository.failPendingAsTimedOut(id, now) != 1) {
            return false;
        }
        Transaction tx = transactionRepository.findById(id)
                .orElseThrow(() -> new IllegalStateException("timed-out transaction " + id + " vanished"));
        outboxService.append(TOPIC_STATUS_UPDATED, stableEventId(id, TOPIC_STATUS_UPDATED, "TransactionFailed"),
                id.toString(), "TransactionFailed",
                finalEvent("TransactionFailed", tx, TransactionStatus.FAILED, REASON_TIMEOUT));
        outboxService.append(TOPIC_TRANSACTION_TIMED_OUT, stableEventId(id, TOPIC_TRANSACTION_TIMED_OUT, "TransactionTimedOut"),
                id.toString(), "TransactionTimedOut", timedOutEvent(tx));
        log.info("Transaction {} timed out in PENDING", id);
        return true;
    }

    private TransactionTimedOutEvent timedOutEvent(Transaction tx) {
        TransactionTimedOutEvent.Payload payload = new TransactionTimedOutEvent.Payload();
        payload.setTransactionId(tx.getId().toString());
        payload.setCardToken(tx.getCardToken());

        TransactionTimedOutEvent event = new TransactionTimedOutEvent();
        event.setEventId(stableEventId(tx.getId(), TOPIC_TRANSACTION_TIMED_OUT, "TransactionTimedOut").toString());
        event.setEventType("TransactionTimedOut");
        event.setSourceService(SOURCE_SERVICE);
        event.setTraceId(MDC.get("traceId"));
        event.setOccurredAt(Instant.now());
        event.setPayload(payload);
        return event;
    }

    @Transactional(readOnly = true)
    public Optional<Transaction> getTransaction(String transactionId) {
        UUID id = UUID.fromString(transactionId);
        return transactionRepository.findById(id);
    }

    /** Lookup-only: the transaction created under an InitiateTransaction Idempotency-Key, if any. */
    @Transactional(readOnly = true)
    public Optional<Transaction> findByIdempotencyKey(String idempotencyKey) {
        return idempotencyKeyService.find(idempotencyKey)
                .flatMap(stored -> transactionRepository.findById(stored.resourceId()));
    }

    private TransactionInitiatedEvent buildInitiatedEvent(Transaction tx) {
        TransactionInitiatedEvent.Payload payload = new TransactionInitiatedEvent.Payload();
        payload.setTransactionId(tx.getId().toString());
        payload.setCardToken(tx.getCardToken());
        payload.setMaskedCardNumber(tx.getMaskedCardNumber());
        payload.setCardholderName(tx.getCardholderName());
        payload.setAmount(tx.getAmount());
        payload.setCurrencyCode(tx.getCurrencyCode());
        payload.setMerchantId(tx.getMerchantId());

        return new TransactionInitiatedEvent(null, payload);
    }
}
