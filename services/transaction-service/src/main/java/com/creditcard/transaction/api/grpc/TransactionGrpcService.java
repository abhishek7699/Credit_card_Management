package com.creditcard.transaction.api.grpc;

import com.creditcard.transaction.domain.Transaction;
import com.creditcard.transaction.grpc.v1.GetTransactionRequest;
import com.creditcard.transaction.grpc.v1.GetTransactionResponse;
import com.creditcard.transaction.grpc.v1.InitiateTransactionRequest;
import com.creditcard.transaction.grpc.v1.InitiateTransactionResponse;
import com.creditcard.transaction.grpc.v1.LookupTransactionByIdempotencyKeyRequest;
import com.creditcard.transaction.grpc.v1.LookupTransactionByIdempotencyKeyResponse;
import com.creditcard.transaction.grpc.v1.TransactionServiceGrpc;
import com.creditcard.mastercard.developers.AccountValidationUnavailableException;
import com.creditcard.transaction.grpc.v1.ValidateCardRequest;
import com.creditcard.transaction.grpc.v1.ValidateCardResponse;
import com.creditcard.transaction.service.CardInputChecks;
import com.creditcard.transaction.service.CardValidationService;
import com.creditcard.transaction.service.IdempotencyKeyService;
import com.creditcard.transaction.service.TransactionService;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.server.service.GrpcService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.Optional;

@GrpcService
public class TransactionGrpcService extends TransactionServiceGrpc.TransactionServiceImplBase {

    /** Matches the idempotency_keys.idempotency_key column width. */
    static final int MAX_IDEMPOTENCY_KEY_LENGTH = 255;

    private static final Logger log = LoggerFactory.getLogger(TransactionGrpcService.class);

    private final TransactionService transactionService;
    private final CardValidationService cardValidationService;
    private final CardInputChecks cardInputChecks;

    public TransactionGrpcService(TransactionService transactionService, CardValidationService cardValidationService,
                                  CardInputChecks cardInputChecks) {
        this.transactionService = transactionService;
        this.cardValidationService = cardValidationService;
        this.cardInputChecks = cardInputChecks;
    }

    /**
     * Checks a card without charging or storing it. The request message is never logged (its toString would
     * print the card number and CVC), and errors carry fixed descriptions only, never card data.
     */
    @Override
    public void validateCard(ValidateCardRequest request, StreamObserver<ValidateCardResponse> responseObserver) {
        try {
            CardValidationService.Outcome outcome = cardValidationService.validate(
                    request.getCardNumber(), request.getCardExpiry(), request.getCvv(), request.getCardholderName());
            responseObserver.onNext(ValidateCardResponse.newBuilder()
                    .setStatus(outcome.status().name())
                    .setReferenceId(outcome.referenceId())
                    .setLast4(outcome.last4())
                    .build());
            responseObserver.onCompleted();
        } catch (IllegalArgumentException e) {
            responseObserver.onError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()).asRuntimeException());
        } catch (AccountValidationUnavailableException e) {
            log.warn("Card validation unavailable: {}", e.getMessage());
            responseObserver.onError(Status.UNAVAILABLE
                    .withDescription("Card validation is unavailable").asRuntimeException());
        } catch (Exception e) {
            log.error("Card validation failed: {}", e.getClass().getSimpleName());
            responseObserver.onError(Status.INTERNAL.withDescription("Card validation failed").asRuntimeException());
        }
    }

    @Override
    public void initiateTransaction(
            InitiateTransactionRequest request,
            StreamObserver<InitiateTransactionResponse> responseObserver) {

        if (request.getCardNumber().isBlank()) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("card_number is required")
                    .asRuntimeException());
            return;
        }
        if (request.getCardholderName().isBlank()) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("cardholder_name is required")
                    .asRuntimeException());
            return;
        }
        if (request.getAmount().isBlank()) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("amount is required")
                    .asRuntimeException());
            return;
        }
        if (request.getCurrencyCode().isBlank()) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("currency_code is required")
                    .asRuntimeException());
            return;
        }

        // Basic card checks (Luhn, number length, expiry, CVV), before anything is tokenized or stored. The
        // messages are fixed text, never the card data, so they can go straight back to the caller as a 400.
        try {
            cardInputChecks.check(request.getCardNumber(), request.getCardExpiry(), request.getCvv());
        } catch (IllegalArgumentException e) {
            responseObserver.onError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()).asRuntimeException());
            return;
        }

        String idempotencyKey = IdempotencyKeyInterceptor.CONTEXT_KEY.get();
        if (idempotencyKey != null && idempotencyKey.isBlank()) {
            idempotencyKey = null;
        }
        if (idempotencyKey != null && idempotencyKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("idempotency-key must be at most " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters")
                    .asRuntimeException());
            return;
        }

        try {
            BigDecimal amount = new BigDecimal(request.getAmount());
            IdempotencyKeyService.StoredResult result = transactionService.initiateTransaction(
                    idempotencyKey,
                    request.getCardNumber(),
                    request.getCardholderName(),
                    amount,
                    request.getCurrencyCode(),
                    request.getMerchantId()
            );

            responseObserver.onNext(InitiateTransactionResponse.newBuilder()
                    .setTransactionId(result.resourceId().toString())
                    .setStatus(result.status())
                    .build());
            responseObserver.onCompleted();

        } catch (NumberFormatException e) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("amount must be a valid decimal number")
                    .asRuntimeException());
        } catch (Exception e) {
            responseObserver.onError(Status.INTERNAL
                    .withDescription("Transaction initiation failed")
                    .withCause(e)
                    .asRuntimeException());
        }
    }

    /**
     * Lookup-only (never creates or charges). Booking's checkout sweep calls it with the attempt id
     * it sent as the InitiateTransaction key, to learn whether that call was processed.
     */
    @Override
    public void lookupTransactionByIdempotencyKey(
            LookupTransactionByIdempotencyKeyRequest request,
            StreamObserver<LookupTransactionByIdempotencyKeyResponse> responseObserver) {

        String key = request.getIdempotencyKey();
        if (key.isBlank()) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("idempotency_key is required")
                    .asRuntimeException());
            return;
        }
        if (key.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("idempotency_key must be at most " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters")
                    .asRuntimeException());
            return;
        }

        try {
            LookupTransactionByIdempotencyKeyResponse.Builder response =
                    LookupTransactionByIdempotencyKeyResponse.newBuilder();
            transactionService.findByIdempotencyKey(key).ifPresent(tx -> response
                    .setFound(true)
                    .setTransactionId(tx.getId().toString())
                    .setStatus(tx.getStatus().name()));
            responseObserver.onNext(response.build());
            responseObserver.onCompleted();
        } catch (RuntimeException e) {
            responseObserver.onError(Status.INTERNAL
                    .withDescription("Idempotency-key lookup failed")
                    .withCause(e)
                    .asRuntimeException());
        }
    }

    @Override
    public void getTransaction(
            GetTransactionRequest request,
            StreamObserver<GetTransactionResponse> responseObserver) {

        if (request.getTransactionId().isBlank()) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("transaction_id is required")
                    .asRuntimeException());
            return;
        }

        try {
            Optional<Transaction> found = transactionService.getTransaction(request.getTransactionId());
            if (found.isEmpty()) {
                responseObserver.onError(Status.NOT_FOUND
                        .withDescription("Transaction not found: " + request.getTransactionId())
                        .asRuntimeException());
                return;
            }

            Transaction tx = found.get();
            responseObserver.onNext(GetTransactionResponse.newBuilder()
                    .setTransactionId(tx.getId().toString())
                    .setMaskedCardNumber(tx.getMaskedCardNumber())
                    .setCardholderName(tx.getCardholderName())
                    .setAmount(tx.getAmount().toPlainString())
                    .setCurrencyCode(tx.getCurrencyCode())
                    .setStatus(tx.getStatus().name())
                    .setCreatedAt(tx.getCreatedAt() != null ? tx.getCreatedAt().toString() : "")
                    .setUpdatedAt(tx.getUpdatedAt() != null ? tx.getUpdatedAt().toString() : "")
                    .setMerchantId(tx.getMerchantId() != null ? tx.getMerchantId() : "")
                    .build());
            responseObserver.onCompleted();

        } catch (IllegalArgumentException e) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("Invalid transaction_id format")
                    .asRuntimeException());
        } catch (Exception e) {
            responseObserver.onError(Status.INTERNAL
                    .withDescription("Failed to retrieve transaction")
                    .withCause(e)
                    .asRuntimeException());
        }
    }
}
