package com.creditcard.notification.kafka;

import com.creditcard.notification.kafka.event.BookingConfirmedEvent;
import com.creditcard.notification.service.NotificationService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class BookingConfirmedListenerTest {

    @Mock
    private NotificationService notificationService;

    @InjectMocks
    private BookingConfirmedListener listener;

    private static final BookingConfirmedEvent EVENT =
            new BookingConfirmedEvent("e1", "BookingConfirmed", "booking-service", Instant.now(), null);

    @Test
    void event_isHandedToTheServiceAndAcknowledged() {
        ConsumerRecord<String, BookingConfirmedEvent> record = new ConsumerRecord<>("booking.confirmed", 0, 0L, "b-1", EVENT);
        Acknowledgment ack = mock(Acknowledgment.class);

        listener.onMessage(record, ack);

        verify(notificationService).processBookingConfirmedEvent(EVENT);
        verify(ack).acknowledge();
    }

    @Test
    void nullPayload_isDiscardedAndAcknowledged() {
        ConsumerRecord<String, BookingConfirmedEvent> record = new ConsumerRecord<>("booking.confirmed", 0, 0L, "b-1", null);
        Acknowledgment ack = mock(Acknowledgment.class);

        listener.onMessage(record, ack);

        verify(notificationService, never()).processBookingConfirmedEvent(any());
        verify(ack).acknowledge();
    }

    @Test
    void serviceThrows_offsetStillAcknowledged() {
        ConsumerRecord<String, BookingConfirmedEvent> record = new ConsumerRecord<>("booking.confirmed", 0, 0L, "b-1", EVENT);
        Acknowledgment ack = mock(Acknowledgment.class);
        doThrow(new RuntimeException("boom")).when(notificationService).processBookingConfirmedEvent(any());

        listener.onMessage(record, ack);

        verify(ack).acknowledge();
    }
}
