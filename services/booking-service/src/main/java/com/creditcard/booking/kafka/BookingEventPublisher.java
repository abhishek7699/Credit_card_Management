package com.creditcard.booking.kafka;

import com.creditcard.booking.kafka.event.BookingConfirmedEvent;

/** Sends booking events to other services. Best effort: a failure is logged and never fails the booking. */
public interface BookingEventPublisher {

    void publish(BookingConfirmedEvent event);
}
