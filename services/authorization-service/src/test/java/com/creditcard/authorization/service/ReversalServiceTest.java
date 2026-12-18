package com.creditcard.authorization.service;

import com.creditcard.authorization.domain.AuthorizationOutcome;
import com.creditcard.authorization.domain.AuthorizationRecord;
import com.creditcard.authorization.domain.CardAccount;
import com.creditcard.authorization.domain.CardAccountStatus;
import com.creditcard.authorization.domain.TimeoutMarker;
import com.creditcard.authorization.processor.MastercardGatewayProcessor;
import com.creditcard.authorization.processor.PaymentProcessor;
import com.creditcard.authorization.processor.ProcessorDecision;
import com.creditcard.authorization.processor.ProcessorOutcome;
import com.creditcard.authorization.processor.SimulatedProcessor;
import com.creditcard.authorization.repository.AuthorizationRecordRepository;
import com.creditcard.authorization.repository.CardAccountRepository;
import com.creditcard.authorization.repository.TimeoutMarkerRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Void releases the hold and refund restores the credit, each once per event, through the processor. */
@ExtendWith(MockitoExtension.class)
class ReversalServiceTest {

    private static final String TOKEN = "vault:v1:tok";

    @Mock private IdempotencyService idempotencyService;
    @Mock private CardAccountRepository cardAccountRepository;
    @Mock private AuthorizationRecordRepository authorizationRecordRepository;
    @Mock private TimeoutMarkerRepository timeoutMarkerRepository;
    @Mock private PaymentProcessor processor;

    private final UUID txId = UUID.randomUUID();

    private CardAccount account(String credit) {
        CardAccount account = new CardAccount();
        account.setCardToken(TOKEN);
        account.setStatus(CardAccountStatus.ACTIVE);
        account.setCreditLimit(new BigDecimal("1000.00"));
        account.setAvailableCredit(new BigDecimal(credit));
        account.setCurrencyCode("USD");
        return account;
    }

    private AuthorizationRecord authorized(String amount) {
        AuthorizationRecord record = new AuthorizationRecord();
        record.setTransactionId(txId);
        record.setCardToken(TOKEN);
        record.setRequestedAmount(new BigDecimal(amount));
        record.setCurrencyCode("USD");
        record.setOutcome(AuthorizationOutcome.AUTHORIZED);
        return record;
    }

    private void notDuplicate(String type) {
        when(idempotencyService.buildKey(type, "evt-1")).thenReturn("k");
        when(idempotencyService.isDuplicate("k")).thenReturn(false);
    }

    @Test
    void voidedEvent_releasesTheHold_restoringTheCredit() {
        notDuplicate("TransactionVoided");
        CardAccount account = account("400.00");
        AuthorizationRecord record = authorized("100.00");
        when(cardAccountRepository.findByCardTokenForUpdate(TOKEN)).thenReturn(Optional.of(account));
        when(authorizationRecordRepository.findByTransactionId(txId)).thenReturn(List.of(record));
        ReversalService service = new ReversalService(idempotencyService,
                new SimulatedProcessor(cardAccountRepository, authorizationRecordRepository, timeoutMarkerRepository),
                timeoutMarkerRepository);

        service.onVoided("evt-1", txId, TOKEN);

        assertThat(account.getAvailableCredit()).isEqualByComparingTo("500.00");
        assertThat(record.getOutcome()).isEqualTo(AuthorizationOutcome.RELEASED);
    }

    @Test
    void refundedEvent_restoresTheCredit() {
        notDuplicate("TransactionRefunded");
        CardAccount account = account("400.00");
        AuthorizationRecord record = authorized("100.00");
        when(cardAccountRepository.findByCardTokenForUpdate(TOKEN)).thenReturn(Optional.of(account));
        when(authorizationRecordRepository.findByTransactionId(txId)).thenReturn(List.of(record));
        ReversalService service = new ReversalService(idempotencyService,
                new SimulatedProcessor(cardAccountRepository, authorizationRecordRepository, timeoutMarkerRepository),
                timeoutMarkerRepository);

        service.onRefunded("evt-1", txId, TOKEN);

        assertThat(account.getAvailableCredit()).isEqualByComparingTo("500.00");
        assertThat(record.getOutcome()).isEqualTo(AuthorizationOutcome.REFUNDED);
    }

    @Test
    void aVoidThatArrivesBeforeAnyAuthorization_leavesAMarkerSoALateAuthorizationIsSkipped() {
        notDuplicate("TransactionVoided");
        when(cardAccountRepository.findByCardTokenForUpdate(TOKEN)).thenReturn(Optional.of(account("500.00")));
        when(authorizationRecordRepository.findByTransactionId(txId)).thenReturn(List.of());
        when(timeoutMarkerRepository.existsById(txId)).thenReturn(false);
        SimulatedProcessor simulated = new SimulatedProcessor(cardAccountRepository, authorizationRecordRepository,
                timeoutMarkerRepository);

        new ReversalService(idempotencyService, simulated, timeoutMarkerRepository).onVoided("evt-1", txId, TOKEN);

        org.mockito.ArgumentCaptor<TimeoutMarker> marker = org.mockito.ArgumentCaptor.forClass(TimeoutMarker.class);
        verify(timeoutMarkerRepository).save(marker.capture());
        assertThat(marker.getValue().getTransactionId()).isEqualTo(txId);

        // and the late authorization, which checks the marker under the card lock, decides nothing
        when(timeoutMarkerRepository.existsById(txId)).thenReturn(true);
        assertThat(simulated.authorize(new com.creditcard.authorization.processor.AuthorizeRequest(
                txId, new BigDecimal("10.00"), "USD", "merchant-1", TOKEN)).getOutcome())
                .isEqualTo(ProcessorOutcome.TIMED_OUT_SKIPPED);
    }

    @Test
    void aVoidForAnAlreadyMarkedPayment_doesNotWriteASecondMarker() {
        notDuplicate("TransactionVoided");
        when(processor.releaseHold(txId, TOKEN)).thenReturn(ProcessorDecision.noAuthorization());
        when(timeoutMarkerRepository.existsById(txId)).thenReturn(true);

        new ReversalService(idempotencyService, processor, timeoutMarkerRepository).onVoided("evt-1", txId, TOKEN);

        verify(timeoutMarkerRepository, never()).save(any());
    }

    @Test
    void duplicateEvents_doNothing() {
        when(idempotencyService.buildKey(any(), any())).thenReturn("k");
        when(idempotencyService.isDuplicate("k")).thenReturn(true);
        ReversalService service = new ReversalService(idempotencyService, processor, timeoutMarkerRepository);

        service.onVoided("evt-1", txId, TOKEN);
        service.onRefunded("evt-1", txId, TOKEN);

        verify(processor, never()).releaseHold(any(), any());
        verify(processor, never()).refund(any(), any());
    }

    @Test
    void aRejectedRefund_isLoggedNotThrown() {
        notDuplicate("TransactionRefunded");
        when(processor.refund(txId, TOKEN)).thenReturn(ProcessorDecision.refundRejected("NOPE"));

        new ReversalService(idempotencyService, processor, timeoutMarkerRepository).onRefunded("evt-1", txId, TOKEN);

        verify(processor).refund(txId, TOKEN);
    }

    @Test
    void theMastercardProcessor_rejectsRefundsWithoutCallingAnyone() {
        MastercardGatewayProcessor mastercard = new MastercardGatewayProcessor(
                null, authorizationRecordRepository, timeoutMarkerRepository);

        ProcessorDecision decision = mastercard.refund(txId, TOKEN);

        assertThat(decision.getOutcome()).isEqualTo(ProcessorOutcome.REFUND_REJECTED);
        assertThat(decision.getReasonCode()).isEqualTo("MASTERCARD_REFUND_NOT_SUPPORTED");
        verify(authorizationRecordRepository, never()).save(any());
        assertThat(mock(PaymentProcessor.class)).isNotNull();
    }
}
