package com.creditcard.booking.kafka;

import com.creditcard.booking.kafka.event.BookingConfirmedEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Used when {@code booking.events.enabled=false} (tests with no Kafka broker): publishes nothing. */
@Component
@ConditionalOnProperty(name = "booking.events.enabled", havingValue = "false")
public class NoopBookingEventPublisher implements BookingEventPublisher {

    @Override
    public void publish(BookingConfirmedEvent event) {
        // Intentionally empty.
    }
}
