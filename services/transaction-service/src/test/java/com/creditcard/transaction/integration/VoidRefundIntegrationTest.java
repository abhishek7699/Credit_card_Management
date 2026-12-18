package com.creditcard.transaction.integration;

import com.creditcard.transaction.api.kafka.FraudAlertListener;
import com.creditcard.transaction.api.kafka.TransactionSettledListener;
import com.creditcard.transaction.domain.OutboxEvent;
import com.creditcard.transaction.domain.Transaction;
import com.creditcard.transaction.domain.TransactionStatus;
import com.creditcard.transaction.repository.OutboxRepository;
import com.creditcard.transaction.repository.TransactionRepository;
import com.creditcard.transaction.service.InvalidTransactionStateException;
import com.creditcard.transaction.service.TransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.vault.core.VaultTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Void, refund and fraud blocking against a real database: the status really moves, the outbox gets exactly
 * one event per change, a second call changes nothing, and a fraud alert voids an AUTHORIZED payment but
 * leaves a SETTLED one alone.
 */
@SpringBootTest
@Testcontainers
@EmbeddedKafka(
        partitions = 1,
        topics = {"transaction.initiated", "transaction.status.updated", "transaction.authorization.result",
                "transaction.voided", "transaction.refunded", "fraud.alert.raised", "transaction.settled"},
        bootstrapServersProperty = "spring.kafka.bootstrap-servers"
)
@ActiveProfiles("test")
class VoidRefundIntegrationTest {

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

    @Autowired private TransactionService transactionService;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private FraudAlertListener fraudAlertListener;
    @Autowired private TransactionSettledListener settledListener;

    private UUID seed(TransactionStatus status) {
        Transaction tx = new Transaction();
        tx.setCardToken("vault:v1:token");
        tx.setMaskedCardNumber("****-****-****-1111");
        tx.setCardholderName("Jane Doe");
        tx.setAmount(new BigDecimal("75.00"));
        tx.setCurrencyCode("USD");
        tx.setMerchantId("merchant-001");
        tx.setStatus(status);
        return transactionRepository.save(tx).getId();
    }

    private List<OutboxEvent> events(UUID id, String topic) {
        return outboxRepository.findAll().stream()
                .filter(e -> e.getMessageKey().equals(id.toString()) && e.getTopic().equals(topic))
                .toList();
    }

    private TransactionStatus status(UUID id) {
        return transactionRepository.findById(id).orElseThrow().getStatus();
    }

    private String alert(UUID id) {
        return "{\"eventId\":\"" + UUID.randomUUID() + "\",\"transactionId\":\"" + id + "\",\"cardToken\":\"t\"}";
    }

    @Test
    void voidAuthorized_setsVoided_writesOneEvent_andASecondVoidChangesNothing() {
        UUID id = seed(TransactionStatus.AUTHORIZED);

        assertThat(transactionService.voidTransaction(id, "REQUESTED").getStatus()).isEqualTo(TransactionStatus.VOIDED);
        assertThat(transactionService.voidTransaction(id, "REQUESTED").getStatus()).isEqualTo(TransactionStatus.VOIDED);

        assertThat(status(id)).isEqualTo(TransactionStatus.VOIDED);
        assertThat(events(id, "transaction.voided")).hasSize(1);
    }

    @Test
    void void_ofAPaymentInAnyOtherState_isRejectedAndWritesNothing() {
        for (TransactionStatus status : new TransactionStatus[]{TransactionStatus.PENDING, TransactionStatus.DECLINED,
                TransactionStatus.FAILED, TransactionStatus.SETTLED, TransactionStatus.REFUNDED}) {
            UUID id = seed(status);
            assertThatThrownBy(() -> transactionService.voidTransaction(id, "REQUESTED"))
                    .isInstanceOf(InvalidTransactionStateException.class);
            assertThat(status(id)).isEqualTo(status);
            assertThat(events(id, "transaction.voided")).isEmpty();
        }
    }

    @Test
    void refundSettled_setsRefunded_writesOneEvent_andASecondRefundChangesNothing() {
        UUID id = seed(TransactionStatus.SETTLED);

        assertThat(transactionService.refundTransaction(id).getStatus()).isEqualTo(TransactionStatus.REFUNDED);
        assertThat(transactionService.refundTransaction(id).getStatus()).isEqualTo(TransactionStatus.REFUNDED);

        assertThat(events(id, "transaction.refunded")).hasSize(1);
    }

    @Test
    void refund_ofAnUnsettledOrVoidedPayment_isRejected() {
        for (TransactionStatus status : new TransactionStatus[]{TransactionStatus.AUTHORIZED, TransactionStatus.VOIDED,
                TransactionStatus.PENDING, TransactionStatus.DECLINED}) {
            UUID id = seed(status);
            assertThatThrownBy(() -> transactionService.refundTransaction(id))
                    .isInstanceOf(InvalidTransactionStateException.class);
            assertThat(status(id)).isEqualTo(status);
            assertThat(events(id, "transaction.refunded")).isEmpty();
        }
    }

    @Test
    void fraudAlert_voidsAnAuthorizedPayment_withTheFraudReason() {
        UUID id = seed(TransactionStatus.AUTHORIZED);

        fraudAlertListener.onFraudAlert(alert(id), mock(Acknowledgment.class));

        assertThat(status(id)).isEqualTo(TransactionStatus.VOIDED);
        List<OutboxEvent> voided = events(id, "transaction.voided");
        assertThat(voided).hasSize(1);
        assertThat(voided.get(0).getPayload()).contains("\"reasonCode\":\"FRAUD\"");
    }

    @Test
    void fraudAlert_doesNotVoidASettledPayment() {
        UUID id = seed(TransactionStatus.SETTLED);

        fraudAlertListener.onFraudAlert(alert(id), mock(Acknowledgment.class));

        assertThat(status(id)).isEqualTo(TransactionStatus.SETTLED);
        assertThat(events(id, "transaction.voided")).isEmpty();
    }

    @Test
    void fraudAlert_whileThePaymentIsStillPending_blocksIt_andALateAuthorizationCannotAuthorizeIt() {
        UUID id = seed(TransactionStatus.PENDING);

        fraudAlertListener.onFraudAlert(alert(id), mock(Acknowledgment.class));
        assertThat(status(id)).isEqualTo(TransactionStatus.VOIDED);
        List<OutboxEvent> voided = events(id, "transaction.voided");
        assertThat(voided).hasSize(1);
        assertThat(voided.get(0).getPayload()).contains("\"reasonCode\":\"FRAUD\"");

        // authorization-service's decision arrives afterwards: it must not move the payment to AUTHORIZED
        transactionService.applyAuthorizationResult(id.toString(), "AUTHORIZED", null);

        assertThat(status(id)).isEqualTo(TransactionStatus.VOIDED);
        assertThat(events(id, "transaction.authorized")).isEmpty();   // so settlement never hears of it
        assertThat(events(id, "transaction.status.updated")).isEmpty();
    }

    @Test
    void fraudAlert_afterTheAuthorizationWon_stillVoidsItAsBefore() {
        UUID id = seed(TransactionStatus.PENDING);
        transactionService.applyAuthorizationResult(id.toString(), "AUTHORIZED", null);
        assertThat(status(id)).isEqualTo(TransactionStatus.AUTHORIZED);

        fraudAlertListener.onFraudAlert(alert(id), mock(Acknowledgment.class));

        assertThat(status(id)).isEqualTo(TransactionStatus.VOIDED);
        assertThat(events(id, "transaction.voided")).hasSize(1);
    }

    @Test
    void anotherFraudAlert_forAnAlreadyVoidedPayment_isANoOpWithoutError() {
        UUID id = seed(TransactionStatus.PENDING);

        fraudAlertListener.onFraudAlert(alert(id), mock(Acknowledgment.class));
        fraudAlertListener.onFraudAlert(alert(id), mock(Acknowledgment.class)); // a different alert, same payment

        assertThat(status(id)).isEqualTo(TransactionStatus.VOIDED);
        assertThat(events(id, "transaction.voided")).hasSize(1);
    }

    @Test
    void sameFraudAlertDeliveredTwice_voidsOnce() {
        UUID id = seed(TransactionStatus.AUTHORIZED);
        String message = alert(id);

        fraudAlertListener.onFraudAlert(message, mock(Acknowledgment.class));
        fraudAlertListener.onFraudAlert(message, mock(Acknowledgment.class));

        assertThat(events(id, "transaction.voided")).hasSize(1);
    }

    @Test
    void settledEvent_movesAnAuthorizedPaymentToSettled_butNotAVoidedOne() {
        UUID authorized = seed(TransactionStatus.AUTHORIZED);
        UUID voided = seed(TransactionStatus.VOIDED);

        settledListener.onSettled("{\"eventId\":\"" + UUID.randomUUID() + "\",\"payload\":{\"transactionId\":\""
                + authorized + "\"}}", mock(Acknowledgment.class));
        settledListener.onSettled("{\"eventId\":\"" + UUID.randomUUID() + "\",\"payload\":{\"transactionId\":\""
                + voided + "\"}}", mock(Acknowledgment.class));

        assertThat(status(authorized)).isEqualTo(TransactionStatus.SETTLED);
        assertThat(status(voided)).isEqualTo(TransactionStatus.VOIDED);
    }
}
