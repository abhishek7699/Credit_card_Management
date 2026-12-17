package com.creditcard.settlement.integration;

import com.creditcard.settlement.domain.SettlementTransaction;
import com.creditcard.settlement.kafka.TransactionAuthorizedListener;
import com.creditcard.settlement.kafka.TransactionReversalListener;
import com.creditcard.settlement.kafka.event.TransactionAuthorizedEvent;
import com.creditcard.settlement.kafka.event.TransactionReversalEvent;
import com.creditcard.settlement.repository.MerchantSettlementRepository;
import com.creditcard.settlement.repository.ProcessedEventRepository;
import com.creditcard.settlement.repository.SettlementBatchRepository;
import com.creditcard.settlement.repository.SettlementTransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.test.JobLauncherTestUtils;
import org.springframework.batch.test.JobRepositoryTestUtils;
import org.springframework.batch.test.context.SpringBatchTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Settlement skips voided payments, marks refunds, and copes with a void that arrives before authorization. */
@SpringBatchTest
@SpringBootTest
@Import(TestKafkaConfig.class)
@EmbeddedKafka(
        partitions = 1,
        topics = {"transaction.authorized", "transaction.settled", "transaction.voided", "transaction.refunded"},
        bootstrapServersProperty = "spring.kafka.bootstrap-servers"
)
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext
class VoidRefundSettlementIntegrationTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:15");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired private JobLauncherTestUtils jobLauncherTestUtils;
    @Autowired private JobRepositoryTestUtils jobRepositoryTestUtils;
    @Autowired private SettlementTransactionRepository txRepository;
    @Autowired private MerchantSettlementRepository merchantRepo;
    @Autowired private SettlementBatchRepository batchRepo;
    @Autowired private ProcessedEventRepository processedEventRepository;
    @Autowired private TransactionAuthorizedListener authorizedListener;
    @Autowired private TransactionReversalListener reversalListener;

    @BeforeEach
    void setUp() {
        jobRepositoryTestUtils.removeJobExecutions();
        processedEventRepository.deleteAll();
        merchantRepo.deleteAll();
        batchRepo.deleteAll();
        txRepository.deleteAll();
    }

    private void authorized(String eventId, UUID txId, String amount) {
        TransactionAuthorizedEvent event = new TransactionAuthorizedEvent();
        event.setEventId(eventId);
        TransactionAuthorizedEvent.Payload payload = new TransactionAuthorizedEvent.Payload();
        payload.setTransactionId(txId);
        payload.setMerchantId("merchant-A");
        payload.setCardToken("tok");
        payload.setMaskedCardNumber("4111-****-****-1111");
        payload.setAmount(new BigDecimal(amount));
        payload.setCurrencyCode("USD");
        payload.setAuthorizedAt(Instant.now());
        event.setPayload(payload);
        authorizedListener.onTransactionAuthorized(event, mock(Acknowledgment.class));
    }

    private TransactionReversalEvent reversal(String eventId, UUID txId, String amount) {
        TransactionReversalEvent event = new TransactionReversalEvent();
        event.setEventId(eventId);
        TransactionReversalEvent.Payload payload = new TransactionReversalEvent.Payload();
        payload.setTransactionId(txId);
        payload.setMerchantId("merchant-A");
        payload.setCardToken("tok");
        payload.setMaskedCardNumber("4111-****-****-1111");
        payload.setAmount(new BigDecimal(amount));
        payload.setCurrencyCode("USD");
        payload.setAuthorizedAt(Instant.now());
        event.setPayload(payload);
        return event;
    }

    private JobExecution runBatch() throws Exception {
        return jobLauncherTestUtils.launchJob(new JobParametersBuilder()
                .addString("batchId", UUID.randomUUID().toString())
                .addString("triggeredAt", Instant.now().toString())
                .addString("triggeredBy", "TEST")
                .toJobParameters());
    }

    private String status(UUID id) {
        return txRepository.findById(id).orElseThrow().getStatus();
    }

    @Test
    void aVoidedPayment_isSkippedByTheBatch_andAnotherOneStillSettles() throws Exception {
        UUID voided = UUID.randomUUID();
        UUID normal = UUID.randomUUID();
        authorized("a-1", voided, "100.00");
        authorized("a-2", normal, "50.00");

        reversalListener.onVoided(reversal("v-1", voided, "100.00"), mock(Acknowledgment.class));

        assertThat(status(voided)).isEqualTo("VOIDED");
        JobExecution execution = runBatch();

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(status(voided)).isEqualTo("VOIDED");
        assertThat(txRepository.findById(voided).orElseThrow().getSettledAt()).isNull();
        assertThat(status(normal)).isEqualTo("SETTLED");
        assertThat(merchantRepo.findAll()).hasSize(1);
        assertThat(merchantRepo.findAll().get(0).getGrossAmount()).isEqualByComparingTo("50.00");
    }

    @Test
    void aVoidThatArrivesBeforeTheAuthorizedEvent_isNotResurrectedByIt() throws Exception {
        UUID txId = UUID.randomUUID();

        reversalListener.onVoided(reversal("v-2", txId, "75.00"), mock(Acknowledgment.class));
        authorized("a-3", txId, "75.00");

        assertThat(status(txId)).isEqualTo("VOIDED");
        runBatch();
        assertThat(status(txId)).isEqualTo("VOIDED");
    }

    @Test
    void aRefund_marksASettledPaymentRefunded_once() throws Exception {
        UUID txId = UUID.randomUUID();
        authorized("a-4", txId, "80.00");
        runBatch();
        assertThat(status(txId)).isEqualTo("SETTLED");

        TransactionReversalEvent refund = reversal("r-1", txId, "80.00");
        reversalListener.onRefunded(refund, mock(Acknowledgment.class));
        reversalListener.onRefunded(refund, mock(Acknowledgment.class)); // redelivered

        SettlementTransaction row = txRepository.findById(txId).orElseThrow();
        assertThat(row.getStatus()).isEqualTo("REFUNDED");
        assertThat(row.getRefundedAt()).isNotNull();
    }

    @Test
    void aRefundForAPaymentThatIsNotSettled_changesNothing() {
        UUID txId = UUID.randomUUID();
        authorized("a-5", txId, "20.00");

        reversalListener.onRefunded(reversal("r-2", txId, "20.00"), mock(Acknowledgment.class));

        assertThat(status(txId)).isEqualTo("AUTHORIZED");
    }

    @Test
    void aVoidForASettledPayment_changesNothing() throws Exception {
        UUID txId = UUID.randomUUID();
        authorized("a-6", txId, "30.00");
        runBatch();

        reversalListener.onVoided(reversal("v-3", txId, "30.00"), mock(Acknowledgment.class));

        assertThat(status(txId)).isEqualTo("SETTLED");
    }
}
