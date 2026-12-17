package com.creditcard.authorization.kafka;

import com.creditcard.authorization.kafka.event.TransactionReversalEvent;
import com.creditcard.authorization.service.ReversalService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class TransactionReversalListenerTest {

    @Mock private ReversalService reversalService;
    @Mock private Acknowledgment ack;

    private final UUID txId = UUID.randomUUID();

    private TransactionReversalEvent event(String eventId, UUID id, String token) {
        TransactionReversalEvent.Payload payload = new TransactionReversalEvent.Payload();
        payload.setTransactionId(id);
        payload.setCardToken(token);
        TransactionReversalEvent event = new TransactionReversalEvent();
        event.setEventId(eventId);
        event.setEventType("TransactionVoided");
        event.setPayload(payload);
        return event;
    }

    @Test
    void voided_releasesThenAcknowledges() {
        new TransactionReversalListener(reversalService).onVoided(event("e-1", txId, "tok"), ack);

        verify(reversalService).onVoided("e-1", txId, "tok");
        verify(ack).acknowledge();
    }

    @Test
    void refunded_restoresThenAcknowledges() {
        new TransactionReversalListener(reversalService).onRefunded(event("e-2", txId, "tok"), ack);

        verify(reversalService).onRefunded("e-2", txId, "tok");
        verify(ack).acknowledge();
    }

    @Test
    void invalidRecords_areDiscardedButAcknowledged() {
        TransactionReversalListener listener = new TransactionReversalListener(reversalService);
        TransactionReversalEvent noPayload = new TransactionReversalEvent();
        noPayload.setEventId("e-3");

        listener.onVoided(null, ack);
        listener.onVoided(noPayload, ack);
        listener.onRefunded(event(null, txId, "tok"), ack);
        listener.onRefunded(event("e-4", null, "tok"), ack);
        listener.onRefunded(event("e-5", txId, null), ack);

        verify(reversalService, never()).onVoided(anyString(), any(), anyString());
        verify(reversalService, never()).onRefunded(any(), any(), any());
    }
}
