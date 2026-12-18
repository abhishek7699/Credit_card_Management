package com.creditcard.transaction.service;

import com.creditcard.transaction.domain.Transaction;
import com.creditcard.transaction.domain.TransactionStatus;
import com.creditcard.transaction.event.TransactionInitiatedEvent;
import com.creditcard.transaction.event.TransactionReversalEvent;
import com.creditcard.transaction.repository.TransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Void (AUTHORIZED to VOIDED) and refund (SETTLED to REFUNDED): each transition, wrong states, double calls. */
@ExtendWith(MockitoExtension.class)
class TransactionReversalServiceTest {

    @Mock private TokenizationService tokenizationService;
    @Mock private TransactionRepository transactionRepository;
    @Mock private KafkaTemplate<String, TransactionInitiatedEvent> kafkaTemplate;
    @Mock private OutboxService outboxService;
    @Mock private IdempotencyKeyService idempotencyKeyService;

    private TransactionService service;
    private final UUID id = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new TransactionService(tokenizationService, transactionRepository, kafkaTemplate, outboxService,
                idempotencyKeyService);
    }

    private Transaction tx(TransactionStatus status) {
        Transaction t = new Transaction();
        t.setId(id);
        t.setCardToken("vault:v1:tok");
        t.setMaskedCardNumber("****-****-****-1111");
        t.setCardholderName("Jane Doe");
        t.setAmount(new BigDecimal("42.50"));
        t.setCurrencyCode("USD");
        t.setMerchantId("merchant-001");
        t.setStatus(status);
        return t;
    }

    private void transitionResult(TransactionStatus from, TransactionStatus to, int rows) {
        when(transactionRepository.transitionStatus(eq(id), eq(from), eq(to), any(Instant.class))).thenReturn(rows);
    }

    @Test
    void void_authorizedPayment_becomesVoidedAndWritesOneVoidedEvent() {
        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(TransactionStatus.AUTHORIZED)))
                .thenReturn(Optional.of(tx(TransactionStatus.VOIDED)));
        transitionResult(TransactionStatus.AUTHORIZED, TransactionStatus.VOIDED, 1);

        Transaction result = service.voidTransaction(id, TransactionService.REASON_REQUESTED);

        assertThat(result.getStatus()).isEqualTo(TransactionStatus.VOIDED);
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(outboxService).append(eq("transaction.voided"), any(UUID.class), eq(id.toString()),
                eq("TransactionVoided"), event.capture());
        TransactionReversalEvent sent = (TransactionReversalEvent) event.getValue();
        assertThat(sent.getEventType()).isEqualTo("TransactionVoided");
        assertThat(sent.getPayload().getCardToken()).isEqualTo("vault:v1:tok");
        assertThat(sent.getPayload().getAmount()).isEqualByComparingTo("42.50");
        assertThat(sent.getPayload().getMerchantId()).isEqualTo("merchant-001");
        assertThat(sent.getPayload().getReasonCode()).isEqualTo("REQUESTED");
    }

    @Test
    void void_carriesTheFraudReason() {
        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(TransactionStatus.AUTHORIZED)));
        transitionResult(TransactionStatus.AUTHORIZED, TransactionStatus.VOIDED, 1);

        service.voidTransaction(id, TransactionService.REASON_FRAUD);

        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(outboxService).append(eq("transaction.voided"), any(UUID.class), eq(id.toString()),
                eq("TransactionVoided"), event.capture());
        assertThat(((TransactionReversalEvent) event.getValue()).getPayload().getReasonCode()).isEqualTo("FRAUD");
    }

    @Test
    void void_alreadyVoided_changesNothingAndWritesNoSecondEvent() {
        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(TransactionStatus.VOIDED)));
        transitionResult(TransactionStatus.AUTHORIZED, TransactionStatus.VOIDED, 0);

        Transaction result = service.voidTransaction(id, TransactionService.REASON_REQUESTED);

        assertThat(result.getStatus()).isEqualTo(TransactionStatus.VOIDED);
        verify(outboxService, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void void_settledPayment_isRejected() {
        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(TransactionStatus.SETTLED)));
        transitionResult(TransactionStatus.AUTHORIZED, TransactionStatus.VOIDED, 0);

        assertThatThrownBy(() -> service.voidTransaction(id, TransactionService.REASON_REQUESTED))
                .isInstanceOf(InvalidTransactionStateException.class)
                .hasMessageContaining("SETTLED");
        verify(outboxService, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void void_pendingDeclinedFailedOrRefunded_areRejected() {
        transitionResult(TransactionStatus.AUTHORIZED, TransactionStatus.VOIDED, 0);
        for (TransactionStatus status : new TransactionStatus[]{TransactionStatus.PENDING, TransactionStatus.DECLINED,
                TransactionStatus.FAILED, TransactionStatus.REFUNDED}) {
            when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(status)));
            assertThatThrownBy(() -> service.voidTransaction(id, TransactionService.REASON_REQUESTED))
                    .isInstanceOf(InvalidTransactionStateException.class);
        }
    }

    @Test
    void void_unknownTransaction_isNotFound() {
        when(transactionRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.voidTransaction(id, TransactionService.REASON_REQUESTED))
                .isInstanceOf(TransactionNotFoundException.class);
    }

    @Test
    void refund_settledPayment_becomesRefundedAndWritesOneRefundedEvent() {
        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(TransactionStatus.SETTLED)))
                .thenReturn(Optional.of(tx(TransactionStatus.REFUNDED)));
        transitionResult(TransactionStatus.SETTLED, TransactionStatus.REFUNDED, 1);

        Transaction result = service.refundTransaction(id);

        assertThat(result.getStatus()).isEqualTo(TransactionStatus.REFUNDED);
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(outboxService).append(eq("transaction.refunded"), any(UUID.class), eq(id.toString()),
                eq("TransactionRefunded"), event.capture());
        assertThat(((TransactionReversalEvent) event.getValue()).getPayload().getAmount()).isEqualByComparingTo("42.50");
    }

    @Test
    void refund_alreadyRefunded_changesNothing() {
        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(TransactionStatus.REFUNDED)));
        transitionResult(TransactionStatus.SETTLED, TransactionStatus.REFUNDED, 0);

        assertThat(service.refundTransaction(id).getStatus()).isEqualTo(TransactionStatus.REFUNDED);
        verify(outboxService, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void refund_authorizedVoidedOrPendingPayment_isRejected() {
        transitionResult(TransactionStatus.SETTLED, TransactionStatus.REFUNDED, 0);
        for (TransactionStatus status : new TransactionStatus[]{TransactionStatus.AUTHORIZED, TransactionStatus.VOIDED,
                TransactionStatus.PENDING}) {
            when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(status)));
            assertThatThrownBy(() -> service.refundTransaction(id))
                    .isInstanceOf(InvalidTransactionStateException.class);
        }
    }

    @Test
    void fraudVoid_ofAPendingPayment_blocksItAndWritesOneVoidedEventWithTheFraudReason() {
        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(TransactionStatus.PENDING)));
        transitionResult(TransactionStatus.AUTHORIZED, TransactionStatus.VOIDED, 0);
        transitionResult(TransactionStatus.PENDING, TransactionStatus.VOIDED, 1);

        service.voidTransaction(id, TransactionService.REASON_FRAUD);

        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(outboxService).append(eq("transaction.voided"), any(UUID.class), eq(id.toString()),
                eq("TransactionVoided"), event.capture());
        assertThat(((TransactionReversalEvent) event.getValue()).getPayload().getReasonCode()).isEqualTo("FRAUD");
    }

    @Test
    void fraudVoid_ofAnAuthorizedPayment_neverTriesPending() {
        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(TransactionStatus.AUTHORIZED)));
        transitionResult(TransactionStatus.AUTHORIZED, TransactionStatus.VOIDED, 1);

        service.voidTransaction(id, TransactionService.REASON_FRAUD);

        verify(transactionRepository, never()).transitionStatus(eq(id), eq(TransactionStatus.PENDING),
                eq(TransactionStatus.VOIDED), any(Instant.class));
    }

    @Test
    void requestedVoid_ofAPendingPayment_isStillRejected() {
        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(TransactionStatus.PENDING)));
        transitionResult(TransactionStatus.AUTHORIZED, TransactionStatus.VOIDED, 0);

        assertThatThrownBy(() -> service.voidTransaction(id, TransactionService.REASON_REQUESTED))
                .isInstanceOf(InvalidTransactionStateException.class);
        verify(transactionRepository, never()).transitionStatus(eq(id), eq(TransactionStatus.PENDING),
                eq(TransactionStatus.VOIDED), any(Instant.class));
    }

    @Test
    void fraudVoid_ofASettledOrAlreadyVoidedPayment_isRejectedOrANoOp() {
        transitionResult(TransactionStatus.AUTHORIZED, TransactionStatus.VOIDED, 0);
        transitionResult(TransactionStatus.PENDING, TransactionStatus.VOIDED, 0);

        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(TransactionStatus.SETTLED)));
        assertThatThrownBy(() -> service.voidTransaction(id, TransactionService.REASON_FRAUD))
                .isInstanceOf(InvalidTransactionStateException.class);

        when(transactionRepository.findById(id)).thenReturn(Optional.of(tx(TransactionStatus.VOIDED)));
        assertThat(service.voidTransaction(id, TransactionService.REASON_FRAUD).getStatus())
                .isEqualTo(TransactionStatus.VOIDED);
        verify(outboxService, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void markSettled_movesOnlyAnAuthorizedPayment() {
        when(transactionRepository.transitionStatus(eq(id), eq(TransactionStatus.AUTHORIZED),
                eq(TransactionStatus.SETTLED), any(Instant.class))).thenReturn(1).thenReturn(0);

        assertThat(service.markSettled(id)).isTrue();
        assertThat(service.markSettled(id)).isFalse();
    }
}
