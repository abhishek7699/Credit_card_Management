package com.creditcard.booking.kafka;

import com.creditcard.booking.kafka.event.BookingConfirmedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Sends {@link BookingConfirmedEvent} to Kafka after the booking has committed. Best effort: the guest's
 * booking is already confirmed, so a Kafka problem is logged and the email is simply not sent (see BACKLOG:
 * no outbox for this event yet). The send itself is asynchronous.
 */
@Component
@ConditionalOnProperty(name = "booking.events.enabled", havingValue = "true", matchIfMissing = true)
public class KafkaBookingEventPublisher implements BookingEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaBookingEventPublisher.class);

    private final KafkaTemplate<String, BookingConfirmedEvent> kafkaTemplate;

    public KafkaBookingEventPublisher(
            @Qualifier("bookingEventKafkaTemplate") KafkaTemplate<String, BookingConfirmedEvent> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    @Override
    public void publish(BookingConfirmedEvent event) {
        String bookingId = event.payload().bookingId();
        try {
            kafkaTemplate.send(BookingConfirmedEvent.TOPIC, bookingId, event).whenComplete((result, error) -> {
                if (error != null) {
                    log.warn("Could not publish BookingConfirmed for booking {}: {}", bookingId, error.getMessage());
                }
            });
        } catch (RuntimeException e) {
            log.warn("Could not publish BookingConfirmed for booking {}: {}", bookingId, e.getMessage());
        }
    }
}
