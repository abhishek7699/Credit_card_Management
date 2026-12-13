package com.creditcard.booking.kafka;

import com.creditcard.booking.kafka.event.BookingConfirmedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KafkaBookingEventPublisherTest {

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, BookingConfirmedEvent> template = mock(KafkaTemplate.class);
    private final KafkaBookingEventPublisher publisher = new KafkaBookingEventPublisher(template);

    private static BookingConfirmedEvent event() {
        return BookingConfirmedEvent.of(new BookingConfirmedEvent.Payload("b-1", "jane@example.com", "Jane Doe", "106",
                "STANDARD", "2030-01-10", "2030-01-13", 3, "USD",
                List.of(new BookingConfirmedEvent.Line("ROOM", "Room charge", new BigDecimal("417.00"))),
                new BigDecimal("425.34"), new BigDecimal("50.54"), new BigDecimal("475.88")), Instant.now());
    }

    @Test
    void publish_sendsToTheBookingConfirmedTopic_keyedByBookingId() {
        when(template.send(eq("booking.confirmed"), eq("b-1"), any(BookingConfirmedEvent.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        publisher.publish(event());

        verify(template).send(eq("booking.confirmed"), eq("b-1"), any(BookingConfirmedEvent.class));
    }

    @Test
    void publish_aBrokerFailureAfterTheSend_isLoggedNotThrown() {
        when(template.send(any(String.class), any(String.class), any(BookingConfirmedEvent.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        assertThatCode(() -> publisher.publish(event())).doesNotThrowAnyException();
    }

    @Test
    void publish_aFailureWhileSending_isLoggedNotThrown() {
        when(template.send(any(String.class), any(String.class), any(BookingConfirmedEvent.class)))
                .thenThrow(new IllegalStateException("metadata timeout"));

        assertThatCode(() -> publisher.publish(event())).doesNotThrowAnyException();
    }
}
