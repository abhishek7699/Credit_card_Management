package com.creditcard.notification.kafka;

import com.creditcard.notification.kafka.event.BookingConfirmedEvent;
import com.creditcard.notification.service.NotificationService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/** Emails the guest when booking-service confirms an online booking. */
@Component
public class BookingConfirmedListener {

    private static final Logger log = LoggerFactory.getLogger(BookingConfirmedListener.class);

    private final NotificationService notificationService;

    public BookingConfirmedListener(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @KafkaListener(
        topics = "booking.confirmed",
        containerFactory = "bookingConfirmedContainerFactory",
        groupId = "${spring.kafka.consumer.group-id}"
    )
    public void onMessage(ConsumerRecord<String, BookingConfirmedEvent> record, Acknowledgment ack) {
        try {
            if (record.value() == null) {
                log.warn("Received null BookingConfirmedEvent payload — discarding");
                return;
            }
            notificationService.processBookingConfirmedEvent(record.value());
        } catch (Exception e) {
            log.warn("Error processing BookingConfirmedEvent: {}", e.getMessage());
        } finally {
            ack.acknowledge();
        }
    }
}
