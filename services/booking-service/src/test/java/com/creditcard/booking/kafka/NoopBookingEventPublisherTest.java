package com.creditcard.booking.kafka;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;

class NoopBookingEventPublisherTest {

    @Test
    void publish_doesNothing() {
        assertThatCode(() -> new NoopBookingEventPublisher().publish(null)).doesNotThrowAnyException();
    }
}
