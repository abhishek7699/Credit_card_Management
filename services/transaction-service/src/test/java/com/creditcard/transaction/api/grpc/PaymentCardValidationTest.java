package com.creditcard.transaction.api.grpc;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.creditcard.mastercard.developers.AccountValidationClient;
import com.creditcard.mastercard.developers.MastercardDevelopersConfig;
import com.creditcard.transaction.grpc.v1.InitiateTransactionRequest;
import com.creditcard.transaction.grpc.v1.InitiateTransactionResponse;
import com.creditcard.transaction.service.CardInputChecks;
import com.creditcard.transaction.service.CardValidationService;
import com.creditcard.transaction.service.IdempotencyKeyService;
import com.creditcard.transaction.service.TransactionService;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.file.Path;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Mastercard Account Validation on every payment (POST /api/v1/transactions and the checkout charge both reach
 * {@code initiateTransaction}). Everything is real except TransactionService: the handler, the card checks, the
 * validation service and a signed Account Validation client talking to WireMock. No Mastercard credentials.
 */
class PaymentCardValidationTest {

    private static final String PASSWORD = "changeit";
    private static final String ALIAS = "test-key";
    private static final String VALIDATIONS = "/common/account-validations";
    private static final String MASTERCARD = "5102589999999913";
    private static final String VISA = "4111111111111111";

    @TempDir
    static Path tmp;
    static WireMockServer wireMock;
    static PrivateKey signingKey;

    private final TransactionService transactionService = mock(TransactionService.class);
    @SuppressWarnings("unchecked")
    private final StreamObserver<InitiateTransactionResponse> observer = mock(StreamObserver.class);
    private final Clock today = Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC);

    private ListAppender<ILoggingEvent> logs;
    private Logger logger;

    @BeforeAll
    static void startWireMockAndMakeAThrowawayKey() throws Exception {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        Path p12 = tmp.resolve("test.p12");
        Process p = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", ALIAS, "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=test", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", p12.toString(), "-storepass", PASSWORD)
                .redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        assertThat(p.waitFor()).isZero();
        Map<String, String> env = new HashMap<>();
        env.put("MASTERCARD_DEV_CONSUMER_KEY", "test-consumer-key!test-id");
        env.put("MASTERCARD_DEV_KEY_PATH", p12.toString());
        env.put("MASTERCARD_DEV_KEY_ALIAS", ALIAS);
        env.put("MASTERCARD_DEV_KEYSTORE_PASSWORD", PASSWORD);
        signingKey = MastercardDevelopersConfig.fromEnvironment(env).signingKey();
    }

    @AfterAll
    static void stopWireMock() {
        wireMock.stop();
    }

    @BeforeEach
    void resetAndCaptureLogs() {
        wireMock.resetAll();
        logger = (Logger) LoggerFactory.getLogger("com.creditcard");
        logger.setLevel(Level.TRACE);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        when(transactionService.initiateTransaction(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new IdempotencyKeyService.StoredResult(UUID.randomUUID(), "PENDING"));
    }

    @AfterEach
    void stopCapture() {
        logger.detachAppender(logs);
    }

    /** The handler wired to the real validation service, with the switch ON. The client's timeout is generous: the
     *  first signed call in a fresh JVM can be slow, and these tests are about what Mastercard says, not how fast. */
    private TransactionGrpcService handlerWithValidationOn() {
        return handlerWithValidationOn(Duration.ofSeconds(5));
    }

    private TransactionGrpcService handlerWithValidationOn(Duration clientTimeout) {
        MastercardDevelopersConfig config = new MastercardDevelopersConfig(
                "http://localhost:" + wireMock.port() + "/common/", "test-consumer-key!test-id", signingKey,
                MastercardDevelopersConfig.DEFAULT_PARTNER_ID);
        AccountValidationClient client = new AccountValidationClient(config, clientTimeout);
        return handler(client);
    }

    private TransactionGrpcService handler(AccountValidationClient client) {
        return new TransactionGrpcService(transactionService,
                new CardValidationService(provider(client), "AVM_"), new CardInputChecks(today));
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<AccountValidationClient> provider(AccountValidationClient client) {
        ObjectProvider<AccountValidationClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(client);
        return provider;
    }

    private static InitiateTransactionRequest payment(String pan) {
        return InitiateTransactionRequest.newBuilder()
                .setCardNumber(pan)
                .setCardExpiry("10/50")
                .setCvv("123")
                .setCardholderName("Jane Candy-Smith")
                .setAmount("25.00")
                .setCurrencyCode("USD")
                .build();
    }

    private static void sandboxSays(String networkCode, String cvc, String name) {
        wireMock.stubFor(post(urlEqualTo(VALIDATIONS)).willReturn(okJson(
                "{\"networkResponseCode\":\"" + networkCode + "\","
                        + "\"cvcValidationResults\":{\"status\":\"" + cvc + "\"},"
                        + "\"nameValidationResults\":{\"status\":\"" + name + "\"}}")));
    }

    private StatusRuntimeException rejection() {
        ArgumentCaptor<Throwable> error = ArgumentCaptor.forClass(Throwable.class);
        verify(observer).onError(error.capture());
        verify(observer, never()).onNext(any());
        return (StatusRuntimeException) error.getValue();
    }

    // ---- MATCHED: goes through, and only the reference id is kept ----

    @Test
    void matchedGoesThroughAndOnlyTheReferenceIdIsPassedOn() {
        sandboxSays("00", "MATCHED", "MATCHED");

        handlerWithValidationOn().initiateTransaction(payment(MASTERCARD), observer);

        verify(observer).onNext(any());
        verify(observer).onCompleted();
        ArgumentCaptor<String> reference = ArgumentCaptor.forClass(String.class);
        verify(transactionService).initiateTransaction(any(), eq(MASTERCARD), any(), any(), any(), any(), reference.capture());
        assertThat(reference.getValue()).matches("AVM_[0-9a-f]{16}");
        wireMock.verify(1, postRequestedFor(urlEqualTo(VALIDATIONS)));
    }

    // ---- NOT_MATCHED: 402 at the gateway, nothing stored ----

    @Test
    void notMatchedIsRejectedAndNothingIsStored() {
        sandboxSays("05", "NOT_MATCHED", "MATCHED");

        handlerWithValidationOn().initiateTransaction(payment(MASTERCARD), observer);

        StatusRuntimeException thrown = rejection();
        assertThat(thrown.getStatus().getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION);
        assertThat(thrown.getStatus().getDescription())
                .isEqualTo("Card could not be verified with Mastercard. Check the card details or use another card.")
                .doesNotContain(MASTERCARD);
        verify(transactionService, never()).initiateTransaction(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void mastercardRejectingTheCardDataItselfIsNotMatchedToo() {
        wireMock.stubFor(post(urlEqualTo(VALIDATIONS)).willReturn(aResponse().withStatus(400).withBody("{\"Errors\":{}}")));

        handlerWithValidationOn().initiateTransaction(payment(MASTERCARD), observer);

        assertThat(rejection().getStatus().getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION);
        verify(transactionService, never()).initiateTransaction(any(), any(), any(), any(), any(), any(), any());
    }

    // ---- unknown result: 503, never approved ----

    @Test
    void aTimeoutIsRejectedAsUnavailableAndNeverApproved() {
        wireMock.stubFor(post(urlEqualTo(VALIDATIONS)).willReturn(okJson("{\"networkResponseCode\":\"00\"}").withFixedDelay(3000)));

        // A one-second client timeout against an answer that takes three seconds.
        handlerWithValidationOn(Duration.ofSeconds(1)).initiateTransaction(payment(MASTERCARD), observer);

        StatusRuntimeException thrown = rejection();
        assertThat(thrown.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE);
        Metadata trailers = Status.trailersFromThrowable(thrown);
        assertThat(trailers.get(TransactionGrpcService.REJECT_REASON)).isEqualTo(TransactionGrpcService.CARD_VALIDATION_UNAVAILABLE);
        verify(transactionService, never()).initiateTransaction(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aSandboxErrorIsRejectedAndTheMastercardCorrelationIdIsLoggedWithoutCardData() {
        wireMock.stubFor(post(urlEqualTo(VALIDATIONS)).willReturn(
                aResponse().withStatus(500).withHeader("x-mc-correlation-id", "corr-abc-123").withBody("{}")));

        handlerWithValidationOn().initiateTransaction(payment(MASTERCARD), observer);

        assertThat(rejection().getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE);
        verify(transactionService, never()).initiateTransaction(any(), any(), any(), any(), any(), any(), any());
        String logged = String.join("\n", logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(logged).contains("mastercardCorrelationId=corr-abc-123").containsPattern("referenceId=AVM_[0-9a-f]{16}");
        assertThat(logged).doesNotContain(MASTERCARD);
    }

    // ---- not checked: Visa, and the switch off ----

    @Test
    void aVisaNeverCallsMastercardAndGoesStraightOn() {
        sandboxSays("00", "MATCHED", "MATCHED");

        handlerWithValidationOn().initiateTransaction(payment(VISA), observer);

        assertThat(wireMock.getAllServeEvents()).isEmpty();
        verify(observer).onNext(any());
        verify(transactionService).initiateTransaction(any(), eq(VISA), any(), any(), any(), any(), isNull());
    }

    @Test
    void withTheSwitchOffAMastercardCardIsNotCheckedAndNoReferenceIsKept() {
        handler(null).initiateTransaction(payment(MASTERCARD), observer);

        assertThat(wireMock.getAllServeEvents()).isEmpty();
        verify(observer).onNext(any());
        verify(transactionService).initiateTransaction(any(), eq(MASTERCARD), any(), any(), any(), any(), isNull());
    }

    // ---- a retry with the same Idempotency-Key ----

    /** Runs the call with the gRPC idempotency-key value set, the way the interceptor sets it for a real call. */
    private void initiateWithKey(String key, InitiateTransactionRequest request) {
        io.grpc.Context withKey = io.grpc.Context.current().withValue(IdempotencyKeyInterceptor.CONTEXT_KEY, key);
        io.grpc.Context previous = withKey.attach();
        try {
            handlerWithValidationOn().initiateTransaction(request, observer);
        } finally {
            withKey.detach(previous);
        }
    }

    @Test
    void aReplayOfARequestThatAlreadyCreatedItsTransactionIsNotCheckedAgain() {
        // Mastercard would now fail, but the card was cleared the first time and the transaction exists: the retry
        // must get the stored result back, not a 503 for a payment that is already there.
        wireMock.stubFor(post(urlEqualTo(VALIDATIONS)).willReturn(aResponse().withStatus(500).withBody("{}")));
        when(transactionService.findByIdempotencyKey("attempt-1"))
                .thenReturn(java.util.Optional.of(new com.creditcard.transaction.domain.Transaction()));

        initiateWithKey("attempt-1", payment(MASTERCARD));

        assertThat(wireMock.getAllServeEvents()).isEmpty();
        verify(observer).onNext(any());
        verify(observer, never()).onError(any());
        verify(transactionService).initiateTransaction(eq("attempt-1"), eq(MASTERCARD), any(), any(), any(), any(), isNull());
    }

    @Test
    void aKeyThatHasNotCreatedAnythingYetIsStillChecked() {
        sandboxSays("00", "MATCHED", "MATCHED");
        // transactionService.findByIdempotencyKey is unstubbed: it answers "nothing under this key"

        initiateWithKey("attempt-2", payment(MASTERCARD));

        wireMock.verify(1, postRequestedFor(urlEqualTo(VALIDATIONS)));
        verify(transactionService).initiateTransaction(eq("attempt-2"), eq(MASTERCARD), any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.startsWith("AVM_"));
    }
}
