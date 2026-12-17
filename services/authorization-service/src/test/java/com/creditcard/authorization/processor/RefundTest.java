package com.creditcard.authorization.processor;

import com.creditcard.authorization.domain.AuthorizationOutcome;
import com.creditcard.authorization.domain.AuthorizationRecord;
import com.creditcard.authorization.domain.CardAccount;
import com.creditcard.authorization.domain.CardAccountStatus;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The simulator's refund: credit restored once, and nothing to give back the second time. */
@ExtendWith(MockitoExtension.class)
class RefundTest {

    private static final String TOKEN = "vault:v1:tok";

    @Mock private CardAccountRepository cardAccountRepository;
    @Mock private AuthorizationRecordRepository authorizationRecordRepository;
    @Mock private TimeoutMarkerRepository timeoutMarkerRepository;

    private SimulatedProcessor processor() {
        return new SimulatedProcessor(cardAccountRepository, authorizationRecordRepository, timeoutMarkerRepository);
    }

    private static CardAccount account(String availableCredit) {
        CardAccount account = new CardAccount();
        account.setCardToken(TOKEN);
        account.setStatus(CardAccountStatus.ACTIVE);
        account.setCreditLimit(new BigDecimal("1000.00"));
        account.setAvailableCredit(new BigDecimal(availableCredit));
        account.setCurrencyCode("USD");
        return account;
    }

    private static AuthorizationRecord record(UUID txId, AuthorizationOutcome outcome, String amount) {
        AuthorizationRecord record = new AuthorizationRecord();
        record.setTransactionId(txId);
        record.setCardToken(TOKEN);
        record.setRequestedAmount(new BigDecimal(amount));
        record.setCurrencyCode("USD");
        record.setOutcome(outcome);
        return record;
    }

    @Test
    void refundRestoresTheFullAmountAndMarksTheRecordRefunded() {
        UUID txId = UUID.randomUUID();
        CardAccount account = account("400.00");
        AuthorizationRecord record = record(txId, AuthorizationOutcome.AUTHORIZED, "100.00");
        when(cardAccountRepository.findByCardTokenForUpdate(TOKEN)).thenReturn(Optional.of(account));
        when(authorizationRecordRepository.findByTransactionId(txId)).thenReturn(List.of(record));

        ProcessorDecision decision = processor().refund(txId, TOKEN);

        assertThat(decision.getOutcome()).isEqualTo(ProcessorOutcome.REFUNDED);
        assertThat(account.getAvailableCredit()).isEqualByComparingTo("500.00");
        assertThat(record.getOutcome()).isEqualTo(AuthorizationOutcome.REFUNDED);
        verify(cardAccountRepository).save(account);
        verify(authorizationRecordRepository).save(record);
    }

    @Test
    void aSecondRefundFindsNothingLeftAndRestoresNothing() {
        UUID txId = UUID.randomUUID();
        CardAccount account = account("500.00");
        when(cardAccountRepository.findByCardTokenForUpdate(TOKEN)).thenReturn(Optional.of(account));
        when(authorizationRecordRepository.findByTransactionId(txId))
                .thenReturn(List.of(record(txId, AuthorizationOutcome.REFUNDED, "100.00")));

        assertThat(processor().refund(txId, TOKEN).getOutcome()).isEqualTo(ProcessorOutcome.NO_OP);
        assertThat(account.getAvailableCredit()).isEqualByComparingTo("500.00");
        verify(cardAccountRepository, never()).save(any());
    }

    @Test
    void aReleasedOrDeclinedAuthorizationIsNotRefunded() {
        UUID txId = UUID.randomUUID();
        when(cardAccountRepository.findByCardTokenForUpdate(TOKEN)).thenReturn(Optional.of(account("500.00")));
        when(authorizationRecordRepository.findByTransactionId(txId)).thenReturn(List.of(
                record(txId, AuthorizationOutcome.RELEASED, "100.00"),
                record(txId, AuthorizationOutcome.DECLINED, "100.00")));

        assertThat(processor().refund(txId, TOKEN).getOutcome()).isEqualTo(ProcessorOutcome.NO_OP);
        verify(cardAccountRepository, never()).save(any());
    }

    @Test
    void noAuthorizationRecordIsReportedAsSuch() {
        UUID txId = UUID.randomUUID();
        when(cardAccountRepository.findByCardTokenForUpdate(TOKEN)).thenReturn(Optional.of(account("500.00")));
        when(authorizationRecordRepository.findByTransactionId(txId)).thenReturn(List.of());

        assertThat(processor().refund(txId, TOKEN).getOutcome()).isEqualTo(ProcessorOutcome.NO_AUTHORIZATION);
    }

    @Test
    void anAuthorizedRecordWithNoCardAccountIsAnError() {
        UUID txId = UUID.randomUUID();
        when(cardAccountRepository.findByCardTokenForUpdate(TOKEN)).thenReturn(Optional.empty());
        when(authorizationRecordRepository.findByTransactionId(txId))
                .thenReturn(List.of(record(txId, AuthorizationOutcome.AUTHORIZED, "100.00")));

        assertThatThrownBy(() -> processor().refund(txId, TOKEN)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void decisionFactories() {
        assertThat(ProcessorDecision.refunded().getOutcome()).isEqualTo(ProcessorOutcome.REFUNDED);
        ProcessorDecision rejected = ProcessorDecision.refundRejected("WHY");
        assertThat(rejected.getOutcome()).isEqualTo(ProcessorOutcome.REFUND_REJECTED);
        assertThat(rejected.getReasonCode()).isEqualTo("WHY");
    }
}
