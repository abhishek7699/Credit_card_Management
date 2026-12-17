package com.creditcard.notification.service;

import com.creditcard.notification.domain.CardholderContact;
import com.creditcard.notification.domain.NotificationRecord;
import com.creditcard.notification.kafka.event.BookingConfirmedEvent;
import com.creditcard.notification.kafka.event.FraudAlertEvent;
import com.creditcard.notification.kafka.event.TransactionReversalEvent;
import com.creditcard.notification.kafka.event.TransactionStatusEvent;
import com.creditcard.notification.repository.CardholderContactRepository;
import com.creditcard.notification.repository.NotificationRecordRepository;
import com.creditcard.notification.repository.ProcessedEventRepository;
import com.creditcard.notification.service.channel.NotificationChannelGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final CardholderContactRepository contactRepo;
    private final NotificationRecordRepository recordRepo;
    private final ProcessedEventRepository processedEventRepo;
    private final List<NotificationChannelGateway> gateways;

    public NotificationService(CardholderContactRepository contactRepo,
                                NotificationRecordRepository recordRepo,
                                ProcessedEventRepository processedEventRepo,
                                List<NotificationChannelGateway> gateways) {
        this.contactRepo = contactRepo;
        this.recordRepo = recordRepo;
        this.processedEventRepo = processedEventRepo;
        this.gateways = gateways;
    }

    /** Attempts per record, including the first send. Overridable via notification.delivery.* */
    private int maxAttempts = 3;
    /** Base backoff; doubles after each failed attempt (1s, 2s). */
    private long backoffMillis = 1000L;

    @Autowired
    void setDeliveryPolicy(@Value("${notification.delivery.max-attempts:3}") int maxAttempts,
                           @Value("${notification.delivery.backoff-millis:1000}") long backoffMillis) {
        this.maxAttempts = maxAttempts;
        this.backoffMillis = backoffMillis;
    }

    @Transactional
    public void processTransactionEvent(TransactionStatusEvent event) {
        if (event.getEventId() == null || event.getPayload() == null || event.getPayload().getTransactionId() == null) {
            log.warn("Discarding transaction event with null eventId, payload, or transactionId");
            return;
        }

        String key = "notif:" + event.getEventType() + ":" + event.getEventId();
        int inserted = processedEventRepo.insertIfAbsent(key);
        if (inserted == 0) {
            log.debug("Duplicate transaction event, skipping: {}", key);
            return;
        }

        TransactionStatusEvent.Payload payload = event.getPayload();
        Optional<CardholderContact> contactOpt = contactRepo.findById(payload.getCardToken());
        if (contactOpt.isEmpty()) {
            log.warn("No CardholderContact found for cardToken, skipping notification");
            return;
        }

        CardholderContact contact = contactOpt.get();
        if (!contact.isTransactionNotificationsEnabled()) {
            log.debug("Transaction notifications disabled for card token, skipping");
            return;
        }

        String last4 = last4(contact.getMaskedCardNumber());
        String subject = buildTransactionSubject(event.getEventType());
        String body = buildTransactionBody(event.getEventType(), last4, payload.getTransactionId(), payload.getReasonCode());

        List<NotificationRecord> records = buildPendingRecords(event.getEventId(), event.getEventType(), contact, subject, body);
        recordRepo.saveAll(records);
        dispatchRecords(records, contact, subject, body);
    }

    /**
     * Emails the cardholder that a payment was voided or refunded. A void caused by a fraud alert is always
     * sent (it is a security notice); other voids and refunds respect the cardholder's transaction-notification
     * setting. A repeated event is skipped.
     */
    @Transactional
    public void processReversalEvent(TransactionReversalEvent event) {
        if (event.getEventId() == null || event.getEventType() == null || event.getPayload() == null
                || event.getPayload().getTransactionId() == null || event.getPayload().getCardToken() == null) {
            log.warn("Discarding reversal event with missing eventId, eventType, transactionId or cardToken");
            return;
        }

        String key = "notif:" + event.getEventType() + ":" + event.getEventId();
        if (processedEventRepo.insertIfAbsent(key) == 0) {
            log.debug("Duplicate reversal event, skipping: {}", key);
            return;
        }

        TransactionReversalEvent.Payload payload = event.getPayload();
        Optional<CardholderContact> contactOpt = contactRepo.findById(payload.getCardToken());
        if (contactOpt.isEmpty()) {
            log.warn("No CardholderContact found for cardToken, skipping reversal notification");
            return;
        }

        CardholderContact contact = contactOpt.get();
        boolean fraud = "FRAUD".equals(payload.getReasonCode());
        if (!fraud && !contact.isTransactionNotificationsEnabled()) {
            log.debug("Transaction notifications disabled for card token, skipping");
            return;
        }

        String subject = buildReversalSubject(event.getEventType(), fraud);
        String body = buildReversalBody(event.getEventType(), fraud, last4(contact.getMaskedCardNumber()),
                payload.getAmount(), payload.getCurrencyCode(), payload.getTransactionId());

        List<NotificationRecord> records = buildPendingRecords(event.getEventId(), event.getEventType(), contact, subject, body);
        recordRepo.saveAll(records);
        dispatchRecords(records, contact, subject, body);
    }

    public static String buildReversalSubject(String eventType, boolean fraud) {
        if ("TransactionRefunded".equals(eventType)) {
            return "Payment Refunded";
        }
        return fraud ? "URGENT: Payment Blocked and Voided" : "Payment Voided";
    }

    public static String buildReversalBody(String eventType, boolean fraud, String last4,
                                           java.math.BigDecimal amount, String currencyCode, String transactionId) {
        String money = (amount == null ? "" : amount.toPlainString()) + (currencyCode == null ? "" : " " + currencyCode);
        if ("TransactionRefunded".equals(eventType)) {
            return "Refund issued: " + money + " back to the card ending in " + last4 + ". Reference: " + transactionId + ".";
        }
        if (fraud) {
            return "We blocked a payment of " + money + " on the card ending in " + last4
                    + " because of suspicious activity. The payment was voided and you will not be charged. "
                    + "Reference: " + transactionId + ". Contact us immediately if this was you.";
        }
        return "Payment voided: " + money + " on the card ending in " + last4
                + " will not be charged. Reference: " + transactionId + ".";
    }

    @Transactional
    public void processFraudAlertEvent(FraudAlertEvent event) {
        if (event.getEventId() == null || event.getTransactionId() == null) {
            log.warn("Discarding fraud alert event with null eventId or transactionId");
            return;
        }

        String key = "notif:FraudAlertRaised:" + event.getEventId();
        int inserted = processedEventRepo.insertIfAbsent(key);
        if (inserted == 0) {
            log.debug("Duplicate fraud alert event, skipping: {}", key);
            return;
        }

        Optional<CardholderContact> contactOpt = contactRepo.findById(event.getCardToken());
        if (contactOpt.isEmpty()) {
            log.warn("No CardholderContact found for cardToken in fraud alert, skipping");
            return;
        }

        CardholderContact contact = contactOpt.get();
        String last4 = last4(contact.getMaskedCardNumber());
        String subject = buildFraudAlertSubject();

        List<NotificationRecord> records = new ArrayList<>();
        for (NotificationChannelGateway gateway : gateways) {
            String recipientRaw = channelRecipient(gateway.channel(), contact);
            if (recipientRaw == null) continue;

            String body = gateway.channel() == NotificationChannelGateway.NotificationChannel.EMAIL
                    ? buildFraudAlertEmailBody(last4, event.getTriggeredRuleTypes(), event.getAlertId())
                    : buildFraudAlertSmsBody(last4, event.getTriggeredRuleTypes());

            NotificationRecord record = new NotificationRecord();
            record.setEventId(event.getEventId());
            record.setEventType("FraudAlertRaised");
            record.setChannel(gateway.channel().name());
            record.setRecipientMasked(maskRecipient(gateway.channel(), recipientRaw));
            record.setContent(body);
            records.add(record);
        }

        recordRepo.saveAll(records);
        dispatchFraudRecords(records, contact, subject, event.getTriggeredRuleTypes(), last4, event.getAlertId());
    }

    /**
     * Emails the guest the estimated bill for a confirmed online booking. The recipient is the address on the
     * event (no cardholder contact is involved), only the EMAIL channel is used, and a repeated event is
     * skipped. Only the masked address is stored.
     */
    @Transactional
    public void processBookingConfirmedEvent(BookingConfirmedEvent event) {
        BookingConfirmedEvent.Payload payload = event.payload();
        if (event.eventId() == null || payload == null || payload.bookingId() == null
                || payload.guestEmail() == null || payload.guestEmail().isBlank()) {
            log.warn("Discarding booking event with no eventId, payload, bookingId or guest email");
            return;
        }

        String key = "notif:BookingConfirmed:" + event.eventId();
        if (processedEventRepo.insertIfAbsent(key) == 0) {
            log.debug("Duplicate booking event, skipping: {}", key);
            return;
        }

        boolean hasEmailChannel = gateways.stream()
                .anyMatch(g -> g.channel() == NotificationChannelGateway.NotificationChannel.EMAIL);
        if (!hasEmailChannel) {
            log.warn("No email channel configured, skipping booking confirmation");
            return;
        }

        String subject = buildBookingConfirmedSubject(payload);
        String body = buildBookingConfirmedBody(payload);
        NotificationRecord record = new NotificationRecord();
        record.setEventId(event.eventId());
        record.setEventType("BookingConfirmed");
        record.setChannel(NotificationChannelGateway.NotificationChannel.EMAIL.name());
        record.setRecipientMasked(maskEmail(payload.guestEmail()));
        record.setContent(body);
        recordRepo.saveAll(List.of(record));
        dispatchSingle(record, payload.guestEmail(), subject, body);
    }

    public static String buildBookingConfirmedSubject(BookingConfirmedEvent.Payload payload) {
        return "Booking confirmed: room " + payload.roomNumber() + ", " + payload.checkIn() + " to " + payload.checkOut();
    }

    /** Each estimate line as the guest saw it (cost code, description, amount), then the estimated total. */
    public static String buildBookingConfirmedBody(BookingConfirmedEvent.Payload payload) {
        String currency = payload.currency() == null ? "" : " " + payload.currency();
        StringBuilder body = new StringBuilder();
        body.append("Hello ").append(payload.guestName()).append(",\n\n")
            .append("Your booking is confirmed. Booking reference: ").append(payload.bookingId()).append("\n\n")
            .append("Room ").append(payload.roomNumber()).append(" (").append(payload.roomType()).append(")\n")
            .append("Check-in: ").append(payload.checkIn()).append("\n")
            .append("Check-out: ").append(payload.checkOut()).append("\n")
            .append("Nights: ").append(payload.nights()).append("\n\n")
            .append("Estimated bill\n");
        if (payload.lines() != null) {
            for (BookingConfirmedEvent.Line line : payload.lines()) {
                body.append("  ").append(line.costCode()).append("  ").append(line.description())
                    .append("  ").append(line.amount().toPlainString()).append(currency).append("\n");
            }
        }
        body.append("Estimated total: ").append(payload.estimatedTotal() == null ? "" : payload.estimatedTotal().toPlainString())
            .append(currency).append("\n\n")
            .append("Nothing is charged now: you pay at checkout. Extras such as room service or the minibar ")
            .append("are added at checkout, with sales tax.\n");
        return body.toString();
    }

    private List<NotificationRecord> buildPendingRecords(String eventId, String eventType,
                                                          CardholderContact contact,
                                                          String subject, String body) {
        List<NotificationRecord> records = new ArrayList<>();
        for (NotificationChannelGateway gateway : gateways) {
            String recipientRaw = channelRecipient(gateway.channel(), contact);
            if (recipientRaw == null) continue;

            NotificationRecord record = new NotificationRecord();
            record.setEventId(eventId);
            record.setEventType(eventType);
            record.setChannel(gateway.channel().name());
            record.setRecipientMasked(maskRecipient(gateway.channel(), recipientRaw));
            record.setContent(body);
            records.add(record);
        }
        return records;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void updateRecordStatus(NotificationRecord record, String status, String failureReason) {
        record.setStatus(status);
        record.setFailureReason(failureReason);
        if ("SENT".equals(status)) {
            record.setSentAt(Instant.now());
        }
        recordRepo.save(record);
    }

    private void dispatchRecords(List<NotificationRecord> records, CardholderContact contact,
                                  String subject, String body) {
        for (NotificationRecord record : records) {
            String recipient = channelRecipient(
                    NotificationChannelGateway.NotificationChannel.valueOf(record.getChannel()), contact);
            dispatchSingle(record, recipient, subject, body);
        }
    }

    private void dispatchFraudRecords(List<NotificationRecord> records, CardholderContact contact,
                                       String subject, List<String> ruleTypes, String last4, String alertId) {
        for (NotificationRecord record : records) {
            NotificationChannelGateway.NotificationChannel ch =
                    NotificationChannelGateway.NotificationChannel.valueOf(record.getChannel());
            String recipient = channelRecipient(ch, contact);
            String body = ch == NotificationChannelGateway.NotificationChannel.EMAIL
                    ? buildFraudAlertEmailBody(last4, ruleTypes, alertId)
                    : buildFraudAlertSmsBody(last4, ruleTypes);
            dispatchSingle(record, recipient, subject, body);
        }
    }

    /**
     * Sends one record with bounded retry and exponential backoff. The record ends as SENT
     * (real send), LOGGED (log-only channel), or FAILED after the last attempt. Only the
     * exception class name is stored, never its message, which can carry the recipient.
     */
    private void dispatchSingle(NotificationRecord record, String recipient, String subject, String body) {
        NotificationChannelGateway.NotificationChannel ch =
                NotificationChannelGateway.NotificationChannel.valueOf(record.getChannel());
        // Records are built from this same gateway list, so a matching gateway always exists.
        NotificationChannelGateway gateway = gateways.stream()
                .filter(g -> g.channel() == ch)
                .findFirst()
                .orElseThrow();

        String lastError = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                updateRecordStatus(record, gateway.send(recipient, subject, body).name(), null);
                return;
            } catch (Exception e) {
                lastError = e.getClass().getSimpleName();
                log.warn("Channel {} send attempt {}/{} failed: {}", ch, attempt, maxAttempts, lastError);
                if (attempt < maxAttempts && !backoff(attempt)) {
                    break;
                }
            }
        }
        updateRecordStatus(record, "FAILED", "failed after " + maxAttempts + " attempt(s): " + lastError);
    }

    /** Sleeps before the next attempt. Returns false if the thread was interrupted. */
    private boolean backoff(int attempt) {
        try {
            Thread.sleep(backoffMillis * (1L << (attempt - 1)));
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private String channelRecipient(NotificationChannelGateway.NotificationChannel channel,
                                     CardholderContact contact) {
        return switch (channel) {
            case EMAIL -> contact.getEmail();
            case SMS -> contact.getPhoneNumber();
        };
    }

    private String maskRecipient(NotificationChannelGateway.NotificationChannel channel, String raw) {
        return switch (channel) {
            case EMAIL -> maskEmail(raw);
            case SMS -> maskPhone(raw);
        };
    }

    public static String maskEmail(String email) {
        int atIndex = email.indexOf('@');
        if (atIndex <= 0) return "***";
        return email.charAt(0) + "***" + email.substring(atIndex);
    }

    public static String maskPhone(String phone) {
        String digits = phone.replaceAll("[^\\d]", "");
        if (digits.length() < 4) return "***-***-" + digits;
        String last4 = digits.substring(digits.length() - 4);
        return "***-***-" + last4;
    }

    public static String last4(String maskedCardNumber) {
        if (maskedCardNumber == null || maskedCardNumber.length() < 4) return maskedCardNumber;
        return maskedCardNumber.substring(maskedCardNumber.length() - 4);
    }

    public static String buildTransactionSubject(String eventType) {
        return switch (eventType) {
            case "TransactionAuthorized" -> "Payment Approved";
            case "TransactionDeclined"   -> "Payment Declined";
            default                       -> "Payment Failed";
        };
    }

    public static String buildTransactionBody(String eventType, String last4, String transactionId, String reasonCode) {
        return switch (eventType) {
            case "TransactionAuthorized" ->
                    "Payment approved: Card ending in " + last4 + ". Reference: " + transactionId + ".";
            case "TransactionDeclined" ->
                    "Payment declined: Card ending in " + last4 + ". Reason: " + reasonCode + ". Reference: " + transactionId + ".";
            default ->
                    "Payment failed: Card ending in " + last4 + ". Reason: " + reasonCode + ". Reference: " + transactionId + ".";
        };
    }

    public static String buildFraudAlertSubject() {
        return "URGENT: Suspicious Activity Detected";
    }

    public static String buildFraudAlertEmailBody(String last4, List<String> ruleTypes, String alertId) {
        String rules = String.join(", ", ruleTypes);
        return "Suspicious activity detected on card ending in " + last4 + ". " +
               "Triggered by: " + rules + ". Alert ID: " + alertId + ". " +
               "Contact us immediately if this was not you.";
    }

    public static String buildFraudAlertSmsBody(String last4, List<String> ruleTypes) {
        String rules = String.join(", ", ruleTypes);
        return "ALERT: Suspicious activity on card ending in " + last4 + ". " +
               "Triggered by: " + rules + ". Contact us if not you.";
    }
}
