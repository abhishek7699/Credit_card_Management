package com.creditcard.transaction.integration;

import com.creditcard.transaction.domain.OutboxEvent;
import com.creditcard.transaction.repository.OutboxRepository;
import com.creditcard.transaction.repository.TransactionRepository;
import com.creditcard.transaction.service.OutboxPublisher;
import com.creditcard.transaction.service.OutboxRelay;
import com.creditcard.transaction.service.TransactionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.vault.core.VaultTemplate;
import org.springframework.vault.core.VaultTransitOperations;
import org.springframework.vault.support.VaultTransitContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The transaction.initiated event goes through the outbox, not a direct send: written in the same DB
 * transaction as the PENDING row, published right after commit, retried by the relay, and never published
 * for a transaction that did not commit. The scheduled relay is off so each step is driven by the test.
 */
@SpringBootTest(properties = "transaction.outbox.relay-enabled=false")
@Testcontainers
@EmbeddedKafka(
        partitions = 1,
        topics = {"transaction.initiated", "transaction.status.updated", "transaction.authorized"},
        bootstrapServersProperty = "spring.kafka.bootstrap-servers"
)
@ActiveProfiles("test")
class InitiatedEventOutboxIntegrationTest {

    private static final String TOPIC = "transaction.initiated";
    private static final String RAW_PAN = "4111111111111111";

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:15-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @MockBean
    private VaultTemplate vaultTemplate;

    /** Spied so a test can skip the immediate post-commit publish and leave the row for the relay. */
    @SpyBean
    private OutboxPublisher outboxPublisher;

    @Autowired private TransactionService transactionService;
    @Autowired private com.creditcard.transaction.api.grpc.TransactionGrpcService grpcService;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private OutboxRelay outboxRelay;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TransactionTemplate transactionTemplate;

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    @BeforeEach
    void setUp() {
        Mockito.reset(outboxPublisher);
        VaultTransitOperations transit = mock(VaultTransitOperations.class);
        when(vaultTemplate.opsForTransit()).thenReturn(transit);
        when(transit.encrypt(anyString(), any(byte[].class), any(VaultTransitContext.class)))
                .thenReturn("vault:v1:test-token");
    }

    private UUID initiate() {
        return transactionService.initiateTransaction(RAW_PAN, "Outbox Test", new BigDecimal("42.00"), "USD", "merchant-001");
    }

    private static UUID eventIdOf(UUID txId) {
        return TransactionService.stableEventId(txId, TOPIC, "TransactionInitiated");
    }

    @Test
    void aBadAmountOrCurrency_isRefusedWith_INVALID_ARGUMENT_andNothingIsStoredOrPublished() {
        long transactions = transactionRepository.count();
        long outboxRows = outboxRepository.count();
        List<String[]> bad = List.of(
                new String[]{"-1000.00", "USD"}, new String[]{"0", "USD"}, new String[]{"10.123", "USD"},
                new String[]{"50000.01", "USD"}, new String[]{"10.00", "usd"}, new String[]{"10.00", "EUR"});

        for (String[] amountAndCurrency : bad) {
            AtomicReference<Throwable> error = new AtomicReference<>();
            grpcService.initiateTransaction(com.creditcard.transaction.grpc.v1.InitiateTransactionRequest.newBuilder()
                    .setCardNumber(RAW_PAN).setCardExpiry("12/50").setCvv("123").setCardholderName("Bad Amount")
                    .setAmount(amountAndCurrency[0]).setCurrencyCode(amountAndCurrency[1]).setMerchantId("merchant-001")
                    .build(), new io.grpc.stub.StreamObserver<>() {
                @Override public void onNext(com.creditcard.transaction.grpc.v1.InitiateTransactionResponse r) { }
                @Override public void onError(Throwable t) { error.set(t); }
                @Override public void onCompleted() { }
            });

            assertThat(error.get()).isInstanceOf(io.grpc.StatusRuntimeException.class);
            assertThat(((io.grpc.StatusRuntimeException) error.get()).getStatus().getCode())
                    .isEqualTo(io.grpc.Status.Code.INVALID_ARGUMENT);
        }

        assertThat(transactionRepository.count()).isEqualTo(transactions);
        assertThat(outboxRepository.count()).isEqualTo(outboxRows);
        verify(outboxPublisher, never()).publish(any());
    }

    @Test
    void theEventIsWrittenInTheSameCommitAndPublishedRightAfterIt_withoutTheRelay() {
        UUID txId = initiate();

        OutboxEvent row = outboxRepository.findById(eventIdOf(txId)).orElseThrow();
        assertThat(row.getTopic()).isEqualTo(TOPIC);
        assertThat(row.getMessageKey()).isEqualTo(txId.toString());   // key = the transaction id: per-transaction order
        assertThat(row.getSentAt()).isNotNull();                      // published straight after commit, no relay pass

        List<ConsumerRecord<String, String>> records = readAll(txId);
        assertThat(records).hasSize(1);
        assertThat(records.get(0).key()).isEqualTo(txId.toString());
        JsonNode event = parse(records.get(0));
        assertThat(event.get("eventId").asText()).isEqualTo(eventIdOf(txId).toString());
        assertThat(event.get("eventType").asText()).isEqualTo("TransactionInitiated");
    }

    @Test
    void theStoredAndPublishedPayloadHoldsNoCardNumberOrCvv() {
        UUID txId = initiate();

        String stored = outboxRepository.findById(eventIdOf(txId)).orElseThrow().getPayload();
        String published = readAll(txId).get(0).value();

        for (String body : List.of(stored, published)) {
            assertThat(body).doesNotContain(RAW_PAN).doesNotContainIgnoringCase("cvv")
                    .doesNotContainIgnoringCase("cvc").doesNotContainIgnoringCase("expiry");
            assertThat(body).contains("vault:v1:test-token").contains("****-****-****-1111")
                    .contains("Outbox Test");
            assertThat(parseJson(body).path("payload").path("amount").decimalValue()).isEqualByComparingTo("42.00");
            assertThat(parseJson(body).path("payload").fieldNames()).toIterable().containsExactlyInAnyOrder(
                    "transactionId", "cardToken", "maskedCardNumber", "cardholderName", "amount", "currencyCode",
                    "merchantId");
        }
    }

    @Test
    void aCommitThatFails_publishesNothing_andLeavesNoRowBehind() {
        AtomicReference<UUID> txId = new AtomicReference<>();

        try {
            transactionTemplate.executeWithoutResult(status -> {
                txId.set(initiate());
                throw new IllegalStateException("commit does not happen");
            });
        } catch (IllegalStateException expected) {
            // the whole unit of work rolled back
        }

        assertThat(transactionRepository.findById(txId.get())).isEmpty();
        assertThat(outboxRepository.findById(eventIdOf(txId.get()))).isEmpty();
        verify(outboxPublisher, never()).publish(any());
        outboxRelay.relayBatch();
        assertThat(readAll(txId.get())).isEmpty();   // no phantom event for a transaction that never existed
    }

    @Test
    void aSendThatFailsAfterTheCommit_isRetriedByTheRelay() {
        doThrow(new IllegalStateException("kafka down")).when(outboxPublisher).publish(any());
        UUID txId = initiate();
        doCallRealMethod().when(outboxPublisher).publish(any());

        assertThat(transactionRepository.findById(txId)).isPresent();   // the PENDING row is committed
        assertThat(outboxRepository.findById(eventIdOf(txId)).orElseThrow().getSentAt()).isNull();
        assertThat(readAll(txId)).isEmpty();

        outboxRelay.relayBatch();

        assertThat(outboxRepository.findById(eventIdOf(txId)).orElseThrow().getSentAt()).isNotNull();
        assertThat(readAll(txId)).hasSize(1);
    }

    @Test
    void aDuplicatePublish_carriesTheSameEventIdSoConsumersDropIt() {
        UUID txId = initiate();
        // The mark-as-sent write is lost, so the relay sends the same row again.
        jdbcTemplate.update("UPDATE transaction_outbox SET sent_at = NULL WHERE event_id = ?", eventIdOf(txId));
        outboxRelay.relayBatch();

        List<ConsumerRecord<String, String>> records = readAll(txId);
        assertThat(records).hasSize(2);
        assertThat(parse(records.get(0)).get("eventId").asText())
                .isEqualTo(parse(records.get(1)).get("eventId").asText())
                .isEqualTo(eventIdOf(txId).toString());
        assertThat(records.get(0).value()).isEqualTo(records.get(1).value());
    }

    @Test
    void theRelaySendsATransactionsEventsOldestFirst_soTheInitiatedEventGoesBeforeItsResult() {
        doThrow(new IllegalStateException("kafka down")).when(outboxPublisher).publish(any());
        UUID txId = initiate();
        transactionService.applyAuthorizationResult(txId.toString(), "AUTHORIZED", null);
        Mockito.reset(outboxPublisher);   // back to the real publisher: only the relay can send now

        outboxRelay.relayBatch();

        ArgumentCaptor<OutboxEvent> published = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxPublisher, Mockito.atLeast(3)).publish(published.capture());
        List<String> order = published.getAllValues().stream()
                .filter(r -> r.getMessageKey().equals(txId.toString()))
                .map(OutboxEvent::getEventType).toList();
        assertThat(order.get(0)).isEqualTo("TransactionInitiated");
        assertThat(order).containsExactly("TransactionInitiated", "TransactionAuthorized", "TransactionAuthorized");
    }

    private JsonNode parseJson(String body) {
        try {
            return objectMapper.readTree(body);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode parse(ConsumerRecord<String, String> record) {
        try {
            return objectMapper.readTree(record.value());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every record on the topic for one transaction, from the beginning. */
    private List<ConsumerRecord<String, String>> readAll(UUID txId) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(java.util.Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG, "initiated-test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            consumer.subscribe(List.of(TOPIC));
            long deadline = System.currentTimeMillis() + Duration.ofSeconds(3).toMillis();
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                    if (txId.toString().equals(record.key())) {
                        found.add(record);
                    }
                }
            }
        }
        return found;
    }
}
