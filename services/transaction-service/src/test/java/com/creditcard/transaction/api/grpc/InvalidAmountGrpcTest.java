package com.creditcard.transaction.api.grpc;

import com.creditcard.transaction.grpc.v1.InitiateTransactionRequest;
import com.creditcard.transaction.grpc.v1.InitiateTransactionResponse;
import com.creditcard.transaction.service.CardInputChecks;
import com.creditcard.transaction.service.CardValidationService;
import com.creditcard.transaction.service.TransactionService;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A payment with a bad amount or currency is refused at the door: INVALID_ARGUMENT (the gateway answers 400)
 * with a fixed message, and nothing else happens: no Mastercard check, no tokenizing, no transaction, no event.
 */
class InvalidAmountGrpcTest {

    private final TransactionService transactionService = mock(TransactionService.class);
    private final CardValidationService cardValidationService = mock(CardValidationService.class);
    @SuppressWarnings("unchecked")
    private final StreamObserver<InitiateTransactionResponse> observer = mock(StreamObserver.class);
    private TransactionGrpcService grpc;

    @BeforeEach
    void setUp() {
        grpc = new TransactionGrpcService(transactionService, cardValidationService, new CardInputChecks());
    }

    private InitiateTransactionRequest request(String amount, String currency) {
        return InitiateTransactionRequest.newBuilder()
                .setCardNumber("4111111111111111").setCardExpiry("12/50").setCvv("123")
                .setCardholderName("Jane Doe").setAmount(amount).setCurrencyCode(currency)
                .setMerchantId("merchant-001").build();
    }

    @ParameterizedTest
    @CsvSource({
            "-1000.00,USD,amount must be greater than 0",
            "0,USD,amount must be greater than 0",
            "0.00,USD,amount must be greater than 0",
            "10.123,USD,amount must have at most 2 decimal places",
            "50000.01,USD,amount must be at most 50000.00",
            "abc,USD,amount must be a valid decimal number",
            "10.00,usd,currency_code must be 3 uppercase letters",
            "10.00,US,currency_code must be 3 uppercase letters",
            "10.00,EUR,currency_code is not supported"})
    void aBadAmountOrCurrency_isInvalidArgument_andNothingIsStoredCheckedOrPublished(
            String amount, String currency, String message) {
        grpc.initiateTransaction(request(amount, currency), observer);

        ArgumentCaptor<Throwable> error = ArgumentCaptor.forClass(Throwable.class);
        verify(observer).onError(error.capture());
        StatusRuntimeException e = (StatusRuntimeException) error.getValue();
        assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT);
        assertThat(e.getStatus().getDescription()).isEqualTo(message);
        verify(observer, never()).onNext(any());
        verifyNoInteractions(cardValidationService);                 // no Mastercard call
        verify(transactionService, never()).findByIdempotencyKey(anyString());
        verify(transactionService, never()).initiateTransaction(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aGoodAmount_goesThrough() {
        when(transactionService.initiateTransaction(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new com.creditcard.transaction.service.IdempotencyKeyService.StoredResult(
                        java.util.UUID.randomUUID(), "PENDING"));

        grpc.initiateTransaction(request("99.99", "USD"), observer);

        verify(observer).onNext(any());
        verify(observer).onCompleted();
    }
}
