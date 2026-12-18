package com.creditcard.transaction.service;

import com.creditcard.transaction.domain.Transaction;
import com.creditcard.transaction.domain.TransactionStatus;
import com.creditcard.transaction.event.StatusUpdateEvent;
import com.creditcard.transaction.event.TransactionAuthorizedEvent;
import com.creditcard.transaction.event.TransactionInitiatedEvent;
import com.creditcard.transaction.event.TransactionReversalEvent;
import com.creditcard.transaction.event.TransactionTimedOutEvent;
import com.creditcard.transaction.repository.TransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class TransactionService {

    private static final Logger log = LoggerFactory.getLogger(TransactionService.class);
    public static final String TOPIC_TRANSACTION_INITIATED = "transaction.initiated";
    private static final String EVENT_TYPE_INITIATED = "TransactionInitiated";
    public static final String TOPIC_STATUS_UPDATED = "transaction.status.updated";
    public static final String TOPIC_TRANSACTION_AUTHORIZED = "transaction.authorized";
    public static final String TOPIC_TRANSACTION_TIMED_OUT = "transaction.timed_out";
    public static final String TOPIC_TRANSACTION_VOIDED = "transaction.voided";
    public static final String TOPIC_TRANSACTION_REFUNDED = "transaction.refunded";
    public static final String REASON_REQUESTED = "REQUESTED";
    public static final String REASON_FRAUD = "FRAUD";
    private static final String EVENT_TYPE_VOIDED = "TransactionVoided";
    private static final String EVENT_TYPE_REFUNDED = "TransactionRefunded";
    private static final String EVENT_TYPE_AUTHORIZED = "TransactionAuthorized";
    private static final String REASON_TIMEOUT = "TIMEOUT";
    private static final String SOURCE_SERVICE = "transaction-service";

    private final TokenizationService tokenizationService;
    private final TransactionRepository transactionRepository;
    private final OutboxService outboxService;
    private final IdempotencyKeyService idempotencyKeyService;

    public TransactionService(
            TokenizationService tokenizationService,
            TransactionRepository transactionRepository,
            OutboxService outboxService,
            IdempotencyKeyService idempotencyKeyService) {
        this.tokenizationService = tokenizationService;
        this.transactionRepository = transactionRepository;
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

        // Written to the outbox in this same DB transaction, like every other event: a commit that fails
        // publishes nothing, and a send that fails after the commit is retried by the relay. Never a direct send.
        UUID eventId = stableEventId(saved.getId(), TOPIC_TRANSACTION_INITIATED, EVENT_TYPE_INITIATED);
        outboxService.append(TOPIC_TRANSACTION_INITIATED, eventId, saved.getId().toString(), EVENT_TYPE_INITIATED,
                buildInitiatedEvent(saved, eventId));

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

    /**
     * Voids an AUTHORIZED payment. The conditional AUTHORIZED→VOIDED update is the only thing that can
     * win, and the winner writes {@code transaction.voided} to the outbox in the same DB transaction, so
     * the hold is released and settlement skips it exactly once. Voiding a VOIDED payment is a no-op that
     * returns it unchanged; any other status is {@link InvalidTransactionStateException} (409).
     *
     * @param reason REQUESTED (merchant/admin) or FRAUD (automatic)
     */
    @Transactional
    public Transaction voidTransaction(UUID id, String reason) {
        // A fraud alert also blocks a payment still PENDING: it goes straight to VOIDED, so a late authorization
        // result (conditional from PENDING) can never move it to AUTHORIZED. A requested void needs AUTHORIZED.
        List<TransactionStatus> from = REASON_FRAUD.equals(reason)
                ? List.of(TransactionStatus.AUTHORIZED, TransactionStatus.PENDING)
                : List.of(TransactionStatus.AUTHORIZED);
        return reverse(id, "void", from, TransactionStatus.VOIDED, TOPIC_TRANSACTION_VOIDED, EVENT_TYPE_VOIDED, reason);
    }

    /** Refunds the full amount of a SETTLED payment. Same rules as {@link #voidTransaction}, SETTLED→REFUNDED. */
    @Transactional
    public Transaction refundTransaction(UUID id) {
        return reverse(id, "refund", List.of(TransactionStatus.SETTLED), TransactionStatus.REFUNDED,
                TOPIC_TRANSACTION_REFUNDED, EVENT_TYPE_REFUNDED, REASON_REQUESTED);
    }

    /** Moves the payment from the first of {@code from} it is in to {@code to}, writing one event; see callers. */
    private Transaction reverse(UUID id, String action, List<TransactionStatus> from, TransactionStatus to,
                                String topic, String eventType, String reason) {
        Transaction tx = transactionRepository.findById(id).orElseThrow(() -> new TransactionNotFoundException(id));
        for (TransactionStatus source : from) {
            if (transactionRepository.transitionStatus(id, source, to, Instant.now()) == 1) {
                outboxService.append(topic, stableEventId(id, topic, eventType), id.toString(), eventType,
                        reversalEvent(tx, topic, eventType, reason));
                log.info("Transaction {} {}ed from {} (reason {})", id, action, source, reason);
                return transactionRepository.findById(id).orElseThrow(() -> new TransactionNotFoundException(id));
            }
        }
        Transaction current = transactionRepository.findById(id).orElseThrow(() -> new TransactionNotFoundException(id));
        if (current.getStatus() == to) {
            return current; // second call: nothing changes, no second event
        }
        throw new InvalidTransactionStateException(id, action, current.getStatus(), from.get(0));
    }

    /**
     * Records that settlement captured the payment (consumer of {@code transaction.settled}). Conditional
     * from AUTHORIZED, so a payment voided in the meantime stays VOIDED. Returns true when it changed.
     */
    @Transactional
    public boolean markSettled(UUID id) {
        return transactionRepository.transitionStatus(id, TransactionStatus.AUTHORIZED, TransactionStatus.SETTLED,
                Instant.now()) == 1;
    }

    private TransactionReversalEvent reversalEvent(Transaction tx, String topic, String eventType, String reason) {
        Instant now = Instant.now();
        TransactionReversalEvent.Payload payload = new TransactionReversalEvent.Payload();
        payload.setTransactionId(tx.getId().toString());
        payload.setMerchantId(tx.getMerchantId());
        payload.setCardToken(tx.getCardToken());
        payload.setMaskedCardNumber(tx.getMaskedCardNumber());
        payload.setAmount(tx.getAmount());
        payload.setCurrencyCode(tx.getCurrencyCode());
        payload.setReasonCode(reason);
        payload.setAuthorizedAt(tx.getCreatedAt());

        TransactionReversalEvent event = new TransactionReversalEvent();
        event.setEventId(stableEventId(tx.getId(), topic, eventType).toString());
        event.setEventType(eventType);
        event.setSourceService(SOURCE_SERVICE);
        event.setTraceId(MDC.get("traceId"));
        event.setOccurredAt(now);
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

    private TransactionInitiatedEvent buildInitiatedEvent(Transaction tx, UUID eventId) {
        TransactionInitiatedEvent.Payload payload = new TransactionInitiatedEvent.Payload();
        payload.setTransactionId(tx.getId().toString());
        payload.setCardToken(tx.getCardToken());
        payload.setMaskedCardNumber(tx.getMaskedCardNumber());
        payload.setCardholderName(tx.getCardholderName());
        payload.setAmount(tx.getAmount());
        payload.setCurrencyCode(tx.getCurrencyCode());
        payload.setMerchantId(tx.getMerchantId());

        return new TransactionInitiatedEvent(eventId.toString(), MDC.get("traceId"), payload);
    }
}
