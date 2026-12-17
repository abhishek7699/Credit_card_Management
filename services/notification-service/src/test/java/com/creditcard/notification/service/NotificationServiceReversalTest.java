package com.creditcard.notification.service;

import com.creditcard.notification.domain.CardholderContact;
import com.creditcard.notification.domain.NotificationRecord;
import com.creditcard.notification.kafka.TransactionReversalListener;
import com.creditcard.notification.kafka.event.TransactionReversalEvent;
import com.creditcard.notification.repository.CardholderContactRepository;
import com.creditcard.notification.repository.NotificationRecordRepository;
import com.creditcard.notification.repository.ProcessedEventRepository;
import com.creditcard.notification.service.channel.NotificationChannelGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.kafka.support.Acknowledgment;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The cardholder is emailed when a payment is voided (fraud or on request) or refunded. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationServiceReversalTest {

    @Mock private CardholderContactRepository contactRepo;
    @Mock private NotificationRecordRepository recordRepo;
    @Mock private ProcessedEventRepository processedEventRepo;
    @Mock private NotificationChannelGateway emailGateway;
    @Mock private Acknowledgment ack;

    private NotificationService service() {
        when(emailGateway.channel()).thenReturn(NotificationChannelGateway.NotificationChannel.EMAIL);
        when(emailGateway.send(anyString(), anyString(), anyString()))
                .thenReturn(NotificationChannelGateway.DeliveryOutcome.SENT);
        when(processedEventRepo.insertIfAbsent(anyString())).thenReturn(1);
        NotificationService svc = new NotificationService(contactRepo, recordRepo, processedEventRepo, List.of(emailGateway));
        svc.setDeliveryPolicy(1, 0L);
        return svc;
    }

    private CardholderContact contact(boolean notificationsEnabled) {
        CardholderContact c = new CardholderContact();
        c.setCardToken("tok");
        c.setMaskedCardNumber("****-****-****-1234");
        c.setEmail("user@example.com");
        c.setTransactionNotificationsEnabled(notificationsEnabled);
        return c;
    }

    private TransactionReversalEvent event(String type, String reason) {
        TransactionReversalEvent.Payload payload = new TransactionReversalEvent.Payload();
        payload.setTransactionId("tx-1");
        payload.setCardToken("tok");
        payload.setAmount(new BigDecimal("42.50"));
        payload.setCurrencyCode("USD");
        payload.setReasonCode(reason);
        TransactionReversalEvent event = new TransactionReversalEvent();
        event.setEventId("e-1");
        event.setEventType(type);
        event.setPayload(payload);
        return event;
    }

    @Test
    void aFraudVoid_emailsTheCardholder_evenWithTransactionNotificationsOff() {
        when(contactRepo.findById("tok")).thenReturn(Optional.of(contact(false)));

        service().processReversalEvent(event("TransactionVoided", "FRAUD"));

        verify(emailGateway).send(org.mockito.ArgumentMatchers.eq("user@example.com"),
                org.mockito.ArgumentMatchers.eq("URGENT: Payment Blocked and Voided"),
                org.mockito.ArgumentMatchers.contains("suspicious activity"));
        ArgumentCaptor<List<NotificationRecord>> saved = ArgumentCaptor.forClass(List.class);
        verify(recordRepo).saveAll(saved.capture());
        assertThat(saved.getValue()).hasSize(1);
        assertThat(saved.getValue().get(0).getEventType()).isEqualTo("TransactionVoided");
    }

    @Test
    void aRequestedVoid_emailsTheCardholderWhenNotificationsAreOn() {
        when(contactRepo.findById("tok")).thenReturn(Optional.of(contact(true)));

        service().processReversalEvent(event("TransactionVoided", "REQUESTED"));

        verify(emailGateway).send(org.mockito.ArgumentMatchers.eq("user@example.com"),
                org.mockito.ArgumentMatchers.eq("Payment Voided"), org.mockito.ArgumentMatchers.contains("will not be charged"));
    }

    @Test
    void aRefund_emailsTheCardholder() {
        when(contactRepo.findById("tok")).thenReturn(Optional.of(contact(true)));

        service().processReversalEvent(event("TransactionRefunded", "REQUESTED"));

        verify(emailGateway).send(org.mockito.ArgumentMatchers.eq("user@example.com"),
                org.mockito.ArgumentMatchers.eq("Payment Refunded"), org.mockito.ArgumentMatchers.contains("42.50 USD"));
    }

    @Test
    void aRequestedVoid_isNotSentWhenNotificationsAreOff() {
        when(contactRepo.findById("tok")).thenReturn(Optional.of(contact(false)));

        service().processReversalEvent(event("TransactionVoided", "REQUESTED"));

        verify(emailGateway, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void noContact_oneDuplicateOrAnInvalidEvent_sendsNothing() {
        NotificationService svc = service();
        when(contactRepo.findById("tok")).thenReturn(Optional.empty());
        svc.processReversalEvent(event("TransactionVoided", "FRAUD"));

        when(processedEventRepo.insertIfAbsent(anyString())).thenReturn(0);
        when(contactRepo.findById("tok")).thenReturn(Optional.of(contact(true)));
        svc.processReversalEvent(event("TransactionVoided", "FRAUD"));

        svc.processReversalEvent(new TransactionReversalEvent());
        TransactionReversalEvent noCard = event("TransactionVoided", "FRAUD");
        noCard.getPayload().setCardToken(null);
        svc.processReversalEvent(noCard);

        verify(emailGateway, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void theMessagesAreWordedPerKind() {
        assertThat(NotificationService.buildReversalSubject("TransactionRefunded", false)).isEqualTo("Payment Refunded");
        assertThat(NotificationService.buildReversalSubject("TransactionVoided", false)).isEqualTo("Payment Voided");
        assertThat(NotificationService.buildReversalBody("TransactionVoided", false, "1234", null, null, "tx-9"))
                .contains("card ending in 1234").contains("tx-9");
    }

    @Test
    void theListener_handsTheEventOverAndAlwaysAcknowledges() {
        NotificationService svc = org.mockito.Mockito.mock(NotificationService.class);
        TransactionReversalListener listener = new TransactionReversalListener(svc);
        TransactionReversalEvent event = event("TransactionVoided", "FRAUD");

        listener.onMessage(event, ack);
        listener.onMessage(null, ack);
        doThrow(new IllegalStateException("boom")).when(svc).processReversalEvent(event);
        listener.onMessage(event, ack);

        verify(svc, org.mockito.Mockito.times(2)).processReversalEvent(event);
        verify(ack, org.mockito.Mockito.times(3)).acknowledge();
    }
}
