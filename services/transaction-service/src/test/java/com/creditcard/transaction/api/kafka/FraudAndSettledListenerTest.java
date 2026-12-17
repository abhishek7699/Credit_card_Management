package com.creditcard.transaction.api.kafka;

import com.creditcard.transaction.domain.TransactionStatus;
import com.creditcard.transaction.service.IdempotencyService;
import com.creditcard.transaction.service.InvalidTransactionStateException;
import com.creditcard.transaction.service.TransactionNotFoundException;
import com.creditcard.transaction.service.TransactionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FraudAndSettledListenerTest {

    @Mock private TransactionService transactionService;
    @Mock private IdempotencyService idempotencyService;
    @Mock private Acknowledgment ack;

    private FraudAlertListener fraudListener;
    private TransactionSettledListener settledListener;
    private final UUID txId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = new ObjectMapper();
        fraudListener = new FraudAlertListener(transactionService, idempotencyService, mapper);
        settledListener = new TransactionSettledListener(transactionService, idempotencyService, mapper);
        lenient().doAnswer(inv -> { ((Runnable) inv.getArgument(1)).run(); return null; })
                .when(idempotencyService).recordAndExecute(anyString(), any(Runnable.class));
    }

    private String alert(String eventId) {
        return "{\"eventId\":\"" + eventId + "\",\"transactionId\":\"" + txId + "\",\"cardToken\":\"t\"}";
    }

    @Test
    void fraudAlert_voidsThePaymentWithTheFraudReason() {
        fraudListener.onFraudAlert(alert("e-1"), ack);

        verify(idempotencyService).recordAndExecute(eq("tx:FraudAlertRaised:e-1"), any(Runnable.class));
        verify(transactionService).voidTransaction(txId, "FRAUD");
        verify(ack).acknowledge();
    }

    @Test
    void fraudAlert_forAPaymentThatIsNotAuthorized_isLoggedNotApplied() {
        doThrow(new InvalidTransactionStateException(txId, "void", TransactionStatus.SETTLED, TransactionStatus.AUTHORIZED))
                .when(transactionService).voidTransaction(txId, "FRAUD");

        fraudListener.onFraudAlert(alert("e-2"), ack);

        verify(ack).acknowledge(); // consumed, not retried
    }

    @Test
    void fraudAlert_forAnUnknownPayment_isIgnored() {
        doThrow(new TransactionNotFoundException(txId)).when(transactionService).voidTransaction(txId, "FRAUD");

        fraudListener.onFraudAlert(alert("e-3"), ack);

        verify(ack).acknowledge();
    }

    @Test
    void fraudAlert_withABadTransactionId_isIgnored() {
        fraudListener.onFraudAlert("{\"eventId\":\"e-4\",\"transactionId\":\"not-a-uuid\"}", ack);

        verify(transactionService, never()).voidTransaction(any(), anyString());
        verify(ack).acknowledge();
    }

    @Test
    void fraudAlert_missingFieldsOrNotJson_areIgnored() {
        fraudListener.onFraudAlert("{\"eventId\":\"e-5\"}", ack);
        fraudListener.onFraudAlert("not json", ack);

        verify(transactionService, never()).voidTransaction(any(), anyString());
    }

    @Test
    void settledEvent_marksThePaymentSettled() {
        when(transactionService.markSettled(txId)).thenReturn(true);

        settledListener.onSettled("{\"eventId\":\"s-1\",\"payload\":{\"transactionId\":\"" + txId + "\"}}", ack);

        verify(idempotencyService).recordAndExecute(eq("tx:TransactionSettled:s-1"), any(Runnable.class));
        verify(transactionService).markSettled(txId);
        verify(ack).acknowledge();
    }

    @Test
    void settledEvent_forAPaymentVoidedMeanwhile_changesNothing() {
        when(transactionService.markSettled(txId)).thenReturn(false);

        settledListener.onSettled("{\"eventId\":\"s-2\",\"payload\":{\"transactionId\":\"" + txId + "\"}}", ack);

        verify(ack).acknowledge();
    }

    @Test
    void settledEvent_missingFieldsOrNotJson_areIgnored() {
        settledListener.onSettled("{\"eventId\":\"s-3\",\"payload\":{}}", ack);
        settledListener.onSettled("garbage", ack);

        verify(transactionService, never()).markSettled(any());
    }
}
