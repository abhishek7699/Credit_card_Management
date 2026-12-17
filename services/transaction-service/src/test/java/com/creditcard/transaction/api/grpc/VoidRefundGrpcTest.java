package com.creditcard.transaction.api.grpc;

import com.creditcard.transaction.domain.Transaction;
import com.creditcard.transaction.domain.TransactionStatus;
import com.creditcard.transaction.grpc.v1.TransactionActionRequest;
import com.creditcard.transaction.grpc.v1.TransactionActionResponse;
import com.creditcard.transaction.service.CardInputChecks;
import com.creditcard.transaction.service.CardValidationService;
import com.creditcard.transaction.service.InvalidTransactionStateException;
import com.creditcard.transaction.service.TransactionNotFoundException;
import com.creditcard.transaction.service.TransactionService;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VoidRefundGrpcTest {

    @Mock private TransactionService transactionService;
    @Mock private StreamObserver<TransactionActionResponse> observer;

    private TransactionGrpcService grpc;
    private final UUID id = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        grpc = new TransactionGrpcService(transactionService, mock(CardValidationService.class), new CardInputChecks());
    }

    private TransactionActionRequest request(String transactionId) {
        return TransactionActionRequest.newBuilder().setTransactionId(transactionId).build();
    }

    private Transaction tx(TransactionStatus status) {
        Transaction t = new Transaction();
        t.setId(id);
        t.setStatus(status);
        return t;
    }

    private Status.Code errorCode() {
        ArgumentCaptor<Throwable> error = ArgumentCaptor.forClass(Throwable.class);
        verify(observer).onError(error.capture());
        return ((StatusRuntimeException) error.getValue()).getStatus().getCode();
    }

    @Test
    void void_returnsTheVoidedPayment() {
        when(transactionService.voidTransaction(id, "REQUESTED")).thenReturn(tx(TransactionStatus.VOIDED));

        grpc.voidTransaction(request(id.toString()), observer);

        ArgumentCaptor<TransactionActionResponse> response = ArgumentCaptor.forClass(TransactionActionResponse.class);
        verify(observer).onNext(response.capture());
        verify(observer).onCompleted();
        assertThat(response.getValue().getStatus()).isEqualTo("VOIDED");
        assertThat(response.getValue().getTransactionId()).isEqualTo(id.toString());
    }

    @Test
    void refund_returnsTheRefundedPayment() {
        when(transactionService.refundTransaction(id)).thenReturn(tx(TransactionStatus.REFUNDED));

        grpc.refundTransaction(request(id.toString()), observer);

        ArgumentCaptor<TransactionActionResponse> response = ArgumentCaptor.forClass(TransactionActionResponse.class);
        verify(observer).onNext(response.capture());
        assertThat(response.getValue().getStatus()).isEqualTo("REFUNDED");
    }

    @Test
    void wrongState_isFailedPrecondition() {
        when(transactionService.voidTransaction(id, "REQUESTED")).thenThrow(
                new InvalidTransactionStateException(id, "void", TransactionStatus.SETTLED, TransactionStatus.AUTHORIZED));

        grpc.voidTransaction(request(id.toString()), observer);

        assertThat(errorCode()).isEqualTo(Status.Code.FAILED_PRECONDITION);
    }

    @Test
    void unknownPayment_isNotFound() {
        when(transactionService.refundTransaction(id)).thenThrow(new TransactionNotFoundException(id));

        grpc.refundTransaction(request(id.toString()), observer);

        assertThat(errorCode()).isEqualTo(Status.Code.NOT_FOUND);
    }

    @Test
    void badId_isInvalidArgument() {
        grpc.voidTransaction(request("nope"), observer);

        assertThat(errorCode()).isEqualTo(Status.Code.INVALID_ARGUMENT);
    }

    @Test
    void unexpectedFailure_isInternal() {
        when(transactionService.voidTransaction(any(), any())).thenThrow(new IllegalStateException("db down"));

        grpc.voidTransaction(request(id.toString()), observer);

        assertThat(errorCode()).isEqualTo(Status.Code.INTERNAL);
    }
}
