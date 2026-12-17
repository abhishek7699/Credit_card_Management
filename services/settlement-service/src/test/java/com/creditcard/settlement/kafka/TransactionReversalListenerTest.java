package com.creditcard.settlement.kafka;

import com.creditcard.settlement.domain.SettlementTransaction;
import com.creditcard.settlement.kafka.event.TransactionReversalEvent;
import com.creditcard.settlement.repository.ProcessedEventRepository;
import com.creditcard.settlement.repository.SettlementTransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.kafka.support.Acknowledgment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TransactionReversalListenerTest {

    @Mock private ProcessedEventRepository processedEventRepository;
    @Mock private SettlementTransactionRepository txRepository;
    @Mock private Acknowledgment ack;

    private TransactionReversalListener listener;
    private final UUID txId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        listener = new TransactionReversalListener(processedEventRepository, txRepository);
        when(processedEventRepository.insertIfAbsent(anyString())).thenReturn(1);
    }

    private TransactionReversalEvent event(String merchantId) {
        TransactionReversalEvent.Payload payload = new TransactionReversalEvent.Payload();
        payload.setTransactionId(txId);
        payload.setMerchantId(merchantId);
        payload.setCardToken("tok");
        payload.setMaskedCardNumber("4111-****-****-1111");
        payload.setAmount(new BigDecimal("10.00"));
        TransactionReversalEvent event = new TransactionReversalEvent();
        event.setEventId("e-1");
        event.setPayload(payload);
        return event;
    }

    @Test
    void voided_marksTheAuthorizedRow() {
        when(txRepository.markVoided(txId)).thenReturn(1);

        listener.onVoided(event("m-1"), ack);

        verify(processedEventRepository).insertIfAbsent("settlement:TransactionVoided:e-1");
        verify(txRepository, never()).save(any());
        verify(ack).acknowledge();
    }

    @Test
    void voided_beforeTheAuthorizedEvent_recordsAVoidedRow() {
        when(txRepository.markVoided(txId)).thenReturn(0);
        when(txRepository.existsById(txId)).thenReturn(false);

        listener.onVoided(event("m-1"), ack);

        ArgumentCaptor<SettlementTransaction> row = ArgumentCaptor.forClass(SettlementTransaction.class);
        verify(txRepository).save(row.capture());
        assertThat(row.getValue().getStatus()).isEqualTo("VOIDED");
        assertThat(row.getValue().getCurrencyCode()).isEqualTo("USD");
        assertThat(row.getValue().getAuthorizedAt()).isNotNull();
    }

    @Test
    void voided_forARowThatAlreadyMoved_changesNothing() {
        when(txRepository.markVoided(txId)).thenReturn(0);
        when(txRepository.existsById(txId)).thenReturn(true);

        listener.onVoided(event("m-1"), ack);

        verify(txRepository, never()).save(any());
    }

    @Test
    void voided_withNoMerchant_writesNoRow() {
        when(txRepository.markVoided(txId)).thenReturn(0);
        when(txRepository.existsById(txId)).thenReturn(false);

        listener.onVoided(event(null), ack);

        verify(txRepository, never()).save(any());
    }

    @Test
    void duplicateOrInvalidEvents_areIgnoredButAcknowledged() {
        when(processedEventRepository.insertIfAbsent(anyString())).thenReturn(0);
        listener.onVoided(event("m-1"), ack);
        listener.onRefunded(event("m-1"), ack);
        listener.onVoided(null, ack);
        listener.onRefunded(new TransactionReversalEvent(), ack);

        verify(txRepository, never()).markVoided(any());
        verify(txRepository, never()).markRefunded(any(), any());
    }

    @Test
    void refunded_marksTheSettledRow_andAMissingRowIsOnlyLogged() {
        when(txRepository.markRefunded(any(), any(Instant.class))).thenReturn(1).thenReturn(0);

        listener.onRefunded(event("m-1"), ack);
        listener.onRefunded(event("m-1"), ack);

        verify(txRepository, org.mockito.Mockito.times(2)).markRefunded(any(), any(Instant.class));
    }
}
