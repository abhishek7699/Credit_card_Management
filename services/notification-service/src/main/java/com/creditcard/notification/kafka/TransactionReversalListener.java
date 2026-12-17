package com.creditcard.notification.kafka;

import com.creditcard.notification.kafka.event.TransactionReversalEvent;
import com.creditcard.notification.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/** Emails the cardholder when a payment is voided (including by a fraud alert) or refunded. */
@Component
public class TransactionReversalListener {

    private static final Logger log = LoggerFactory.getLogger(TransactionReversalListener.class);

    private final NotificationService notificationService;

    public TransactionReversalListener(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @KafkaListener(topics = {"transaction.voided", "transaction.refunded"},
            containerFactory = "reversalContainerFactory", groupId = "${spring.kafka.consumer.group-id}")
    public void onMessage(TransactionReversalEvent event, Acknowledgment ack) {
        try {
            if (event == null) {
                log.warn("Received null TransactionReversalEvent — discarding");
                return;
            }
            notificationService.processReversalEvent(event);
        } catch (Exception e) {
            log.warn("Error processing TransactionReversalEvent: {}", e.getMessage());
        } finally {
            ack.acknowledge();
        }
    }
}
