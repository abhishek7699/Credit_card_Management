package com.creditcard.transaction.service;

import com.creditcard.transaction.domain.Transaction;
import com.creditcard.transaction.domain.TransactionStatus;
import com.creditcard.transaction.event.TransactionInitiatedEvent;
import com.creditcard.transaction.repository.TransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TransactionServiceTest {

    @Mock
    private TokenizationService tokenizationService;

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private OutboxService outboxService;

    @Mock
    private IdempotencyKeyService idempotencyKeyService;

    private TransactionService transactionService;

    @BeforeEach
    void setUp() {
        transactionService = new TransactionService(tokenizationService, transactionRepository, outboxService, idempotencyKeyService);
    }

    @Test
    void shouldCallTokenizationServiceWithRawPan() {
        String rawPan = "4111111111111111";
        when(tokenizationService.tokenize(rawPan))
                .thenReturn(new TokenResult("vault:v1:abc123", "****-****-****-1111"));
        Transaction savedTx = buildSavedTransaction();
        when(transactionRepository.save(any())).thenReturn(savedTx);

        transactionService.initiateTransaction(rawPan, "Jane Doe", new BigDecimal("50.00"), "USD", "merchant-001");

        verify(tokenizationService).tokenize(rawPan);
    }

    @Test
    void shouldSaveTransactionWithPendingStatusAndToken() {
        when(tokenizationService.tokenize(any()))
                .thenReturn(new TokenResult("vault:v1:token123", "****-****-****-4321"));
        Transaction savedTx = buildSavedTransaction();
        when(transactionRepository.save(any())).thenReturn(savedTx);

        transactionService.initiateTransaction("4321432143214321", "John Smith", new BigDecimal("100.00"), "EUR", "merchant-001");

        ArgumentCaptor<Transaction> captor = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionRepository).save(captor.capture());
        Transaction saved = captor.getValue();

        assertThat(saved.getCardToken()).isEqualTo("vault:v1:token123");
        assertThat(saved.getMaskedCardNumber()).isEqualTo("****-****-****-4321");
        assertThat(saved.getStatus()).isEqualTo(TransactionStatus.PENDING);
        assertThat(saved.getCardholderName()).isEqualTo("John Smith");
        assertThat(saved.getAmount()).isEqualTo(new BigDecimal("100.00"));
        assertThat(saved.getCurrencyCode()).isEqualTo("EUR");
    }

    @Test
    void storesTheCardValidationReferenceAndNothingElseAboutTheCheck() {
        when(tokenizationService.tokenize(any()))
                .thenReturn(new TokenResult("vault:v1:token", "****-****-****-9913"));
        when(transactionRepository.save(any())).thenReturn(buildSavedTransaction());

        transactionService.initiateTransaction("5102589999999913", "Jane Candy-Smith", new BigDecimal("10.00"), "USD",
                "merchant-001", "AVM_0123456789abcdef");

        ArgumentCaptor<Transaction> captor = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionRepository).save(captor.capture());
        assertThat(captor.getValue().getCardValidationReference()).isEqualTo("AVM_0123456789abcdef");
    }

    @Test
    void theCardValidationReferenceIsNullWhenTheCardWasNotChecked() {
        when(tokenizationService.tokenize(any()))
                .thenReturn(new TokenResult("vault:v1:token", "****-****-****-1111"));
        when(transactionRepository.save(any())).thenReturn(buildSavedTransaction());

        transactionService.initiateTransaction("4111111111111111", "Jane Doe", new BigDecimal("10.00"), "USD", "merchant-001");

        ArgumentCaptor<Transaction> captor = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionRepository).save(captor.capture());
        assertThat(captor.getValue().getCardValidationReference()).isNull();
    }

    @Test
    void shouldSetMerchantIdNullWhenBlank() {
        when(tokenizationService.tokenize(any()))
                .thenReturn(new TokenResult("vault:v1:token", "****-****-****-0001"));
        when(transactionRepository.save(any())).thenReturn(buildSavedTransaction());

        transactionService.initiateTransaction("4111111111111111", "Jane Doe", new BigDecimal("10.00"), "USD", "");

        ArgumentCaptor<Transaction> captor = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionRepository).save(captor.capture());
        assertThat(captor.getValue().getMerchantId()).isNull();
    }

    @Test
    void savedEntityShouldNotContainRawPan() {
        String rawPan = "4111111111111111";
        when(tokenizationService.tokenize(rawPan))
                .thenReturn(new TokenResult("vault:v1:opaque", "****-****-****-1111"));
        when(transactionRepository.save(any())).thenReturn(buildSavedTransaction());

        transactionService.initiateTransaction(rawPan, "Jane Doe", new BigDecimal("10.00"), "USD", "merchant-001");

        ArgumentCaptor<Transaction> captor = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionRepository).save(captor.capture());

        assertThat(captor.getValue().getCardToken()).doesNotContain(rawPan);
        assertThat(captor.getValue().getMaskedCardNumber()).doesNotContain(rawPan);
    }

    @Test
    void shouldWriteTheTransactionInitiatedEventToTheOutboxInTheSameTransaction() {
        when(tokenizationService.tokenize(any()))
                .thenReturn(new TokenResult("vault:v1:token123", "****-****-****-9999"));
        Transaction savedTx = buildSavedTransaction();
        when(transactionRepository.save(any())).thenReturn(savedTx);

        transactionService.initiateTransaction("4999999999999999", "Alice", new BigDecimal("25.00"), "GBP", "merchant-001");

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        // The key is the transaction id, so one transaction's events stay in order on one partition.
        verify(outboxService).append(eq("transaction.initiated"), any(UUID.class), eq(savedTx.getId().toString()),
                eq("TransactionInitiated"), eventCaptor.capture());

        TransactionInitiatedEvent event = (TransactionInitiatedEvent) eventCaptor.getValue();
        assertThat(event.getEventType()).isEqualTo("TransactionInitiated");
        assertThat(event.getPayload().getTransactionId()).isEqualTo(savedTx.getId().toString());
        assertThat(event.getPayload().getCardToken()).startsWith("vault:");
        assertThat(event.getPayload().getMaskedCardNumber()).matches("\\*{4}-\\*{4}-\\*{4}-\\d{4}");
        assertThat(event.getPayload().getMerchantId()).isEqualTo("merchant-001");
    }

    @Test
    void theInitiatedEventIdIsDeterministic_soADuplicatePublishIsRecognised() {
        when(tokenizationService.tokenize(any()))
                .thenReturn(new TokenResult("vault:v1:token123", "****-****-****-9999"));
        Transaction savedTx = buildSavedTransaction();
        when(transactionRepository.save(any())).thenReturn(savedTx);

        transactionService.initiateTransaction("4999999999999999", "Alice", new BigDecimal("25.00"), "GBP", "merchant-001");
        transactionService.initiateTransaction("4999999999999999", "Alice", new BigDecimal("25.00"), "GBP", "merchant-001");

        ArgumentCaptor<UUID> rowId = ArgumentCaptor.forClass(UUID.class);
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(outboxService, times(2)).append(eq("transaction.initiated"), rowId.capture(),
                any(String.class), eq("TransactionInitiated"), event.capture());
        UUID expected = TransactionService.stableEventId(savedTx.getId(), "transaction.initiated", "TransactionInitiated");
        assertThat(rowId.getAllValues()).containsOnly(expected);
        assertThat(event.getAllValues()).extracting(e -> ((TransactionInitiatedEvent) e).getEventId())
                .containsOnly(expected.toString());
    }

    @Test
    void theOutboxPayloadHoldsOnlyTheTokenMaskedNumberNameAndAmount_noCardNumberOrCvv() throws Exception {
        String rawPan = "4111111111111111";
        when(tokenizationService.tokenize(rawPan))
                .thenReturn(new TokenResult("vault:v1:opaque", "****-****-****-1111"));
        when(transactionRepository.save(any())).thenReturn(buildSavedTransaction());

        transactionService.initiateTransaction(rawPan, "Jane Doe", new BigDecimal("10.00"), "USD", "merchant-001");

        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(outboxService).append(any(), any(UUID.class), any(), any(), event.capture());
        String json = new com.fasterxml.jackson.databind.ObjectMapper()
                .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                .writeValueAsString(event.getValue());
        assertThat(json).doesNotContain(rawPan).doesNotContainIgnoringCase("cvv")
                .doesNotContainIgnoringCase("cvc").doesNotContainIgnoringCase("expiry");
        // The event is built from the saved row (token, masked number, name, amount), never from the raw input.
        assertThat(json).contains("vault:v1:savedtoken").contains("****-****-****-0000").contains("Jane Doe")
                .contains("\"amount\":50.00");
    }

    @Test
    void aFailedOutboxWriteFailsTheWholeInitiation_nothingIsSentDirectly() {
        when(tokenizationService.tokenize(any()))
                .thenReturn(new TokenResult("vault:v1:token123", "****-****-****-9999"));
        when(transactionRepository.save(any())).thenReturn(buildSavedTransaction());
        doThrow(new IllegalStateException("outbox write failed")).when(outboxService)
                .append(any(), any(), any(), any(), any());

        assertThatThrownBy(() -> transactionService.initiateTransaction(
                "4999999999999999", "Alice", new BigDecimal("25.00"), "GBP", "merchant-001"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldReturnTransactionId() {
        when(tokenizationService.tokenize(any()))
                .thenReturn(new TokenResult("vault:v1:t", "****-****-****-0000"));
        Transaction savedTx = buildSavedTransaction();
        when(transactionRepository.save(any())).thenReturn(savedTx);

        UUID result = transactionService.initiateTransaction("4000000000000000", "X", new BigDecimal("1.00"), "USD", "merchant-001");

        assertThat(result).isEqualTo(savedTx.getId());
    }

    @Test
    void shouldNotSaveTransactionWhenVaultFails() {
        when(tokenizationService.tokenize(any()))
                .thenThrow(new RuntimeException("Vault unavailable"));

        assertThatThrownBy(() ->
                transactionService.initiateTransaction("4111111111111111", "Jane", new BigDecimal("10.00"), "USD", "merchant-001"))
                .isInstanceOf(RuntimeException.class);

        verify(transactionRepository, never()).save(any());
    }

    // ── getTransaction ─────────────────────────────────────────────────────────

    @Test
    void getTransactionShouldReturnTransactionById() {
        Transaction tx = buildTransactionWithStatus(TransactionStatus.AUTHORIZED);
        when(transactionRepository.findById(tx.getId())).thenReturn(Optional.of(tx));

        Optional<Transaction> result = transactionService.getTransaction(tx.getId().toString());

        assertThat(result).isPresent().contains(tx);
    }

    @Test
    void getTransactionShouldReturnEmptyForUnknownId() {
        UUID unknownId = UUID.randomUUID();
        when(transactionRepository.findById(unknownId)).thenReturn(Optional.empty());

        assertThat(transactionService.getTransaction(unknownId.toString())).isEmpty();
    }

    // ── US3: handleFailed ─────────────────────────────────────────────────────

    // ── 013: conditional final-outcome transitions, written to the outbox ─────

    private Transaction buildSavedTransaction() {
        Transaction tx = new Transaction();
        tx.setId(UUID.randomUUID());
        tx.setCardToken("vault:v1:savedtoken");
        tx.setMaskedCardNumber("****-****-****-0000");
        tx.setCardholderName("Jane Doe");
        tx.setAmount(new BigDecimal("50.00"));
        tx.setCurrencyCode("USD");
        tx.setMerchantId("merchant-001");
        tx.setStatus(TransactionStatus.PENDING);
        return tx;
    }

    private Transaction buildTransactionWithStatus(TransactionStatus status) {
        Transaction tx = new Transaction();
        tx.setId(UUID.randomUUID());
        tx.setCardToken("vault:v1:tok");
        tx.setMaskedCardNumber("****-****-****-0000");
        tx.setCardholderName("Test User");
        tx.setAmount(new BigDecimal("50.00"));
        tx.setCurrencyCode("USD");
        tx.setStatus(status);
        return tx;
    }

    private Transaction pendingTransaction(UUID id) {
        Transaction tx = new Transaction();
        tx.setCardToken("vault:v1:token");
        tx.setStatus(TransactionStatus.PENDING);
        try {
            var f = Transaction.class.getDeclaredField("id");
            f.setAccessible(true);
            f.set(tx, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return tx;
    }

    @Test
    void winningAuthorizedTransitionWritesFinalEventToOutbox() {
        UUID id = UUID.randomUUID();
        when(transactionRepository.findById(id)).thenReturn(Optional.of(pendingTransaction(id)));
        when(transactionRepository.transitionStatus(eq(id), eq(TransactionStatus.PENDING),
                eq(TransactionStatus.AUTHORIZED), any())).thenReturn(1);

        transactionService.applyAuthorizationResult(id.toString(), "AUTHORIZED", null);

        ArgumentCaptor<com.creditcard.transaction.event.StatusUpdateEvent> captor =
                ArgumentCaptor.forClass(com.creditcard.transaction.event.StatusUpdateEvent.class);
        verify(outboxService).append(eq("transaction.status.updated"),
                eq(TransactionService.stableEventId(id, "transaction.status.updated", "TransactionAuthorized")),
                eq(id.toString()), eq("TransactionAuthorized"), captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo("TransactionAuthorized");
        assertThat(captor.getValue().getEventId())
                .isEqualTo(TransactionService.stableEventId(id, "transaction.status.updated", "TransactionAuthorized").toString());
        assertThat(captor.getValue().getPayload().getOutcome()).isEqualTo("AUTHORIZED");
        assertThat(captor.getValue().getPayload().getCardToken()).isEqualTo("vault:v1:token");
    }

    @Test
    void winningAuthorizedTransitionAlsoWritesTransactionAuthorizedForSettlement() {
        UUID id = UUID.randomUUID();
        Transaction tx = pendingTransaction(id);
        tx.setMerchantId("merchant-7");
        tx.setMaskedCardNumber("****-****-****-4242");
        tx.setAmount(new java.math.BigDecimal("42.50"));
        tx.setCurrencyCode("USD");
        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx));
        when(transactionRepository.transitionStatus(eq(id), eq(TransactionStatus.PENDING),
                eq(TransactionStatus.AUTHORIZED), any())).thenReturn(1);

        transactionService.applyAuthorizationResult(id.toString(), "AUTHORIZED", null);

        ArgumentCaptor<com.creditcard.transaction.event.TransactionAuthorizedEvent> captor =
                ArgumentCaptor.forClass(com.creditcard.transaction.event.TransactionAuthorizedEvent.class);
        verify(outboxService).append(eq("transaction.authorized"),
                eq(TransactionService.stableEventId(id, "transaction.authorized", "TransactionAuthorized")),
                eq(id.toString()), eq("TransactionAuthorized"), captor.capture());
        var event = captor.getValue();
        assertThat(event.getEventType()).isEqualTo("TransactionAuthorized");
        assertThat(event.getSourceService()).isEqualTo("transaction-service");
        assertThat(event.getOccurredAt()).isNotNull();
        assertThat(event.getPayload().getTransactionId()).isEqualTo(id.toString());
        assertThat(event.getPayload().getMerchantId()).isEqualTo("merchant-7");
        assertThat(event.getPayload().getCardToken()).isEqualTo("vault:v1:token");
        assertThat(event.getPayload().getMaskedCardNumber()).isEqualTo("****-****-****-4242");
        assertThat(event.getPayload().getAmount()).isEqualByComparingTo("42.50");
        assertThat(event.getPayload().getCurrencyCode()).isEqualTo("USD");
        assertThat(event.getPayload().getAuthorizedAt()).isNotNull();
        verify(outboxService, times(2)).append(any(), any(), any(), any(), any());
    }

    @Test
    void winningDeclinedAndFailedTransitionsWriteTheirOwnEventTypes() {
        UUID id = UUID.randomUUID();
        when(transactionRepository.findById(id)).thenReturn(Optional.of(pendingTransaction(id)));
        when(transactionRepository.transitionStatus(eq(id), eq(TransactionStatus.PENDING), any(), any())).thenReturn(1);

        transactionService.applyAuthorizationResult(id.toString(), "DECLINED", "51");
        transactionService.applyAuthorizationResult(id.toString(), "FAILED", "INVALID_EVENT_PAYLOAD");

        verify(outboxService).append(eq("transaction.status.updated"),
                eq(TransactionService.stableEventId(id, "transaction.status.updated", "TransactionDeclined")),
                eq(id.toString()), eq("TransactionDeclined"), any());
        verify(outboxService).append(eq("transaction.status.updated"),
                eq(TransactionService.stableEventId(id, "transaction.status.updated", "TransactionFailed")),
                eq(id.toString()), eq("TransactionFailed"), any());
        verify(outboxService, never()).append(eq("transaction.authorized"), any(), any(), any(), any());
    }

    @Test
    void losingTransitionWritesNothingToOutbox() {
        UUID id = UUID.randomUUID();
        when(transactionRepository.findById(id)).thenReturn(Optional.of(pendingTransaction(id)));
        when(transactionRepository.transitionStatus(eq(id), eq(TransactionStatus.PENDING), any(), any())).thenReturn(0);

        transactionService.applyAuthorizationResult(id.toString(), "AUTHORIZED", null);

        verify(outboxService, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void unknownOutcomeIsIgnoredWithoutTouchingTheRow() {
        UUID id = UUID.randomUUID();

        transactionService.applyAuthorizationResult(id.toString(), "PENDING", null);
        transactionService.applyAuthorizationResult(id.toString(), null, null);

        verify(transactionRepository, never()).transitionStatus(any(), any(), any(), any());
        verify(outboxService, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void resultForUnknownTransactionIsIgnored() {
        UUID id = UUID.randomUUID();
        when(transactionRepository.findById(id)).thenReturn(Optional.empty());

        transactionService.applyAuthorizationResult(id.toString(), "AUTHORIZED", null);

        verify(transactionRepository, never()).transitionStatus(any(), any(), any(), any());
        verify(outboxService, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void stableEventIdIsDeterministicAndDependsOnTopicAndType() {
        UUID id = UUID.randomUUID();
        String status = "transaction.status.updated";

        assertThat(TransactionService.stableEventId(id, status, "TransactionAuthorized"))
                .isEqualTo(TransactionService.stableEventId(id, status, "TransactionAuthorized"));
        assertThat(TransactionService.stableEventId(id, status, "TransactionAuthorized"))
                .isNotEqualTo(TransactionService.stableEventId(id, status, "TransactionDeclined"));
        assertThat(TransactionService.stableEventId(id, status, "TransactionAuthorized"))
                .isNotEqualTo(TransactionService.stableEventId(id, "transaction.authorized", "TransactionAuthorized"));
        assertThat(TransactionService.stableEventId(id, status, "TransactionAuthorized"))
                .isNotEqualTo(TransactionService.stableEventId(UUID.randomUUID(), status, "TransactionAuthorized"));
    }

    @Test
    void timeOutOfAPendingTransactionWritesFailedAndTimedOutToTheOutbox() {
        UUID id = UUID.randomUUID();
        java.time.Instant now = java.time.Instant.parse("2026-11-12T12:00:00Z");
        when(transactionRepository.failPendingAsTimedOut(id, now)).thenReturn(1);
        when(transactionRepository.findById(id)).thenReturn(Optional.of(pendingTransaction(id)));

        assertThat(transactionService.timeOutPending(id, now)).isTrue();

        ArgumentCaptor<com.creditcard.transaction.event.StatusUpdateEvent> status =
                ArgumentCaptor.forClass(com.creditcard.transaction.event.StatusUpdateEvent.class);
        verify(outboxService).append(eq("transaction.status.updated"),
                eq(TransactionService.stableEventId(id, "transaction.status.updated", "TransactionFailed")),
                eq(id.toString()), eq("TransactionFailed"), status.capture());
        assertThat(status.getValue().getPayload().getOutcome()).isEqualTo("FAILED");
        assertThat(status.getValue().getPayload().getReasonCode()).isEqualTo("TIMEOUT");

        ArgumentCaptor<com.creditcard.transaction.event.TransactionTimedOutEvent> timedOut =
                ArgumentCaptor.forClass(com.creditcard.transaction.event.TransactionTimedOutEvent.class);
        verify(outboxService).append(eq("transaction.timed_out"),
                eq(TransactionService.stableEventId(id, "transaction.timed_out", "TransactionTimedOut")),
                eq(id.toString()), eq("TransactionTimedOut"), timedOut.capture());
        assertThat(timedOut.getValue().getEventType()).isEqualTo("TransactionTimedOut");
        assertThat(timedOut.getValue().getPayload().getTransactionId()).isEqualTo(id.toString());
        assertThat(timedOut.getValue().getPayload().getCardToken()).isEqualTo("vault:v1:token");
        verify(outboxService, times(2)).append(any(), any(), any(), any(), any());
    }

    @Test
    void timeOutLosingToAnEarlierOutcomeWritesNothing() {
        UUID id = UUID.randomUUID();
        java.time.Instant now = java.time.Instant.now();
        when(transactionRepository.failPendingAsTimedOut(id, now)).thenReturn(0);

        assertThat(transactionService.timeOutPending(id, now)).isFalse();

        verify(transactionRepository, never()).findById(any());
        verify(outboxService, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void timeOutOfARowThatVanishedFailsLoudly() {
        UUID id = UUID.randomUUID();
        java.time.Instant now = java.time.Instant.now();
        when(transactionRepository.failPendingAsTimedOut(id, now)).thenReturn(1);
        when(transactionRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> transactionService.timeOutPending(id, now))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("vanished");
        verify(outboxService, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void eventTypeIsDefinedOnlyForFinalStatuses() {
        assertThatThrownBy(() -> TransactionService.eventTypeFor(TransactionStatus.PENDING))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a final status");
    }

    @Test
    void finalStatusMappingCoversOnlyTheThreeFinalOutcomes() {
        assertThat(TransactionService.finalStatusFor("AUTHORIZED")).isEqualTo(TransactionStatus.AUTHORIZED);
        assertThat(TransactionService.finalStatusFor("DECLINED")).isEqualTo(TransactionStatus.DECLINED);
        assertThat(TransactionService.finalStatusFor("FAILED")).isEqualTo(TransactionStatus.FAILED);
        assertThat(TransactionService.finalStatusFor("PENDING")).isNull();
        assertThat(TransactionService.finalStatusFor(null)).isNull();
    }
}
