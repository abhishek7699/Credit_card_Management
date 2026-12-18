package com.creditcard.authorization.processor;

import com.creditcard.authorization.domain.AuthorizationOutcome;
import com.creditcard.authorization.domain.AuthorizationRecord;
import com.creditcard.authorization.domain.CardAccount;
import com.creditcard.authorization.domain.CardAccountStatus;
import com.creditcard.authorization.domain.ReasonCode;
import com.creditcard.authorization.kafka.event.TransactionInitiatedEvent;
import com.creditcard.authorization.repository.AuthorizationRecordRepository;
import com.creditcard.authorization.repository.CardAccountRepository;
import com.creditcard.authorization.repository.TimeoutMarkerRepository;
import com.creditcard.authorization.service.AuthorizationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Defense in depth: even if a bad amount got past transaction-service, authorization declines a null, zero or
 * negative amount with INVALID_AMOUNT and never changes (or even reads) available credit. A negative amount would
 * otherwise ADD credit, because the simulator subtracts the amount.
 */
@ExtendWith(MockitoExtension.class)
class InvalidAmountAuthorizationTest {

    private static final String TOKEN = "vault:v1:tok";

    @Mock private CardAccountRepository cardAccountRepository;
    @Mock private AuthorizationRecordRepository authorizationRecordRepository;
    @Mock private TimeoutMarkerRepository timeoutMarkerRepository;

    private SimulatedProcessor simulator() {
        return new SimulatedProcessor(cardAccountRepository, authorizationRecordRepository, timeoutMarkerRepository);
    }

    private static AuthorizeRequest request(BigDecimal amount) {
        return new AuthorizeRequest(UUID.randomUUID(), amount, "USD", "merchant-1", TOKEN);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1000.00", "-0.01", "0", "0.00"})
    void theSimulatorDeclinesANonPositiveAmount_withoutTouchingCredit(String amount) {
        ProcessorDecision decision = simulator().authorize(request(new BigDecimal(amount)));

        assertThat(decision.getOutcome()).isEqualTo(ProcessorOutcome.DECLINED);
        assertThat(decision.getReasonCode()).isEqualTo(ReasonCode.INVALID_AMOUNT.name());
        verifyNoInteractions(cardAccountRepository);          // the card is not even read, let alone changed
        verify(authorizationRecordRepository, never()).save(any());
    }

    @Test
    void theSimulatorDeclinesANullAmount_withoutTouchingCredit() {
        ProcessorDecision decision = simulator().authorize(request(null));

        assertThat(decision.getOutcome()).isEqualTo(ProcessorOutcome.DECLINED);
        assertThat(decision.getReasonCode()).isEqualTo("INVALID_AMOUNT");
        verifyNoInteractions(cardAccountRepository);
    }

    @Test
    void aNegativeAmountNeverAddsCredit_evenOnAnActiveCardWithRoom() {
        CardAccount account = new CardAccount();
        account.setCardToken(TOKEN);
        account.setStatus(CardAccountStatus.ACTIVE);
        account.setCreditLimit(new BigDecimal("1000.00"));
        account.setAvailableCredit(new BigDecimal("500.00"));
        account.setCurrencyCode("USD");

        simulator().authorize(request(new BigDecimal("-1000.00")));

        assertThat(account.getAvailableCredit()).isEqualByComparingTo("500.00");
        verify(cardAccountRepository, never()).save(any());
    }

    @Test
    void aPositiveAmountStillGoesThroughTheNormalChecks() {
        // an unknown card is declined for the card, not for the amount
        ProcessorDecision decision = simulator().authorize(request(new BigDecimal("10.00")));

        assertThat(decision.getReasonCode()).isEqualTo("INVALID_CARD");
    }

    @ParameterizedTest
    @ValueSource(strings = {"-5.00", "0"})
    void theMastercardProcessorNeverSendsANonPositiveAmountToTheGateway(String amount) {
        MastercardGatewayProcessor mastercard = new MastercardGatewayProcessor(
                null, authorizationRecordRepository, timeoutMarkerRepository);   // a null client: any gateway call would NPE

        ProcessorDecision decision = mastercard.authorize(request(new BigDecimal(amount)));

        assertThat(decision.getReasonCode()).isEqualTo("INVALID_AMOUNT");
    }

    @Test
    void theServiceRecordsAndAnswersADeclineForANegativeAmount_andForAMissingOne() {
        AuthorizationService service = new AuthorizationService(simulator(), authorizationRecordRepository);

        var negative = service.authorize(event(new BigDecimal("-1000.00")));
        var missing = service.authorize(event(null));

        assertThat(negative).isPresent();
        assertThat(missing).isPresent();
        ArgumentCaptor<AuthorizationRecord> saved = ArgumentCaptor.forClass(AuthorizationRecord.class);
        verify(authorizationRecordRepository, org.mockito.Mockito.times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(r -> {
            assertThat(r.getOutcome()).isEqualTo(AuthorizationOutcome.DECLINED);
            assertThat(r.getReasonCode()).isEqualTo(ReasonCode.INVALID_AMOUNT);
        });
        assertThat(saved.getAllValues().get(1).getRequestedAmount()).isEqualByComparingTo("0");   // NOT NULL column
        verifyNoInteractions(cardAccountRepository);
    }

    private static TransactionInitiatedEvent event(BigDecimal amount) {
        TransactionInitiatedEvent event = new TransactionInitiatedEvent();
        event.setEventId(UUID.randomUUID().toString());
        TransactionInitiatedEvent.Payload payload = new TransactionInitiatedEvent.Payload();
        payload.setTransactionId(UUID.randomUUID());
        payload.setCardToken(TOKEN);
        payload.setAmount(amount);
        payload.setCurrencyCode("USD");
        payload.setMerchantId("merchant-1");
        event.setPayload(payload);
        return event;
    }
}
