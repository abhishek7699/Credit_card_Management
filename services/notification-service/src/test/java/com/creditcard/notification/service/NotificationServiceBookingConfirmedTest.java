package com.creditcard.notification.service;

import com.creditcard.notification.domain.NotificationRecord;
import com.creditcard.notification.kafka.event.BookingConfirmedEvent;
import com.creditcard.notification.repository.CardholderContactRepository;
import com.creditcard.notification.repository.NotificationRecordRepository;
import com.creditcard.notification.repository.ProcessedEventRepository;
import com.creditcard.notification.service.channel.NotificationChannelGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationServiceBookingConfirmedTest {

    @Mock private CardholderContactRepository contactRepo;
    @Mock private NotificationRecordRepository recordRepo;
    @Mock private ProcessedEventRepository processedEventRepo;
    @Mock private NotificationChannelGateway emailGateway;

    private NotificationService service;

    @BeforeEach
    void setUp() {
        when(emailGateway.channel()).thenReturn(NotificationChannelGateway.NotificationChannel.EMAIL);
        when(emailGateway.send(anyString(), anyString(), anyString()))
                .thenReturn(NotificationChannelGateway.DeliveryOutcome.SENT);
        when(processedEventRepo.insertIfAbsent(anyString())).thenReturn(1);
        service = new NotificationService(contactRepo, recordRepo, processedEventRepo, List.of(emailGateway));
        service.setDeliveryPolicy(3, 0L);
    }

    private static BookingConfirmedEvent event(String email) {
        return new BookingConfirmedEvent("evt-1", "BookingConfirmed", "booking-service", Instant.now(),
                new BookingConfirmedEvent.Payload("b-1", email, "Jane Doe", "106", "STANDARD", "2030-01-10",
                        "2030-01-13", 3, "USD", List.of(
                        new BookingConfirmedEvent.Line("ROOM", "Room charge", new BigDecimal("417.00")),
                        new BookingConfirmedEvent.Line("SVC", "Service fee", new BigDecimal("8.34")),
                        new BookingConfirmedEvent.Line("TAX_SALES", "Sales tax", new BigDecimal("25.52")),
                        new BookingConfirmedEvent.Line("TAX_OCC", "Occupancy tax", new BigDecimal("25.02"))),
                        new BigDecimal("425.34"), new BigDecimal("50.54"), new BigDecimal("475.88")));
    }

    @Test
    void emailListsEveryEstimateLineAndTheEstimatedTotal() {
        service.processBookingConfirmedEvent(event("jane@example.com"));

        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(emailGateway).send(eq("jane@example.com"), subject.capture(), body.capture());
        assertThat(subject.getValue()).isEqualTo("Booking confirmed: room 106, 2030-01-10 to 2030-01-13");
        assertThat(body.getValue())
                .contains("Booking reference: b-1")
                .contains("ROOM  Room charge  417.00 USD")
                .contains("SVC  Service fee  8.34 USD")
                .contains("TAX_SALES  Sales tax  25.52 USD")
                .contains("TAX_OCC  Occupancy tax  25.02 USD")
                .contains("Estimated total: 475.88 USD")
                .contains("Extras such as room service or the minibar are added at checkout");
    }

    @Test
    void theRecordStoresOnlyTheMaskedAddress_andEndsSent() {
        service.processBookingConfirmedEvent(event("jane@example.com"));

        ArgumentCaptor<Iterable<NotificationRecord>> saved = ArgumentCaptor.forClass(Iterable.class);
        verify(recordRepo).saveAll(saved.capture());
        NotificationRecord record = saved.getValue().iterator().next();
        assertThat(record.getEventType()).isEqualTo("BookingConfirmed");
        assertThat(record.getChannel()).isEqualTo("EMAIL");
        assertThat(record.getRecipientMasked()).isEqualTo("j***@example.com");
        assertThat(record.getContent()).doesNotContain("jane@example.com");
        verify(recordRepo).save(record);
        assertThat(record.getStatus()).isEqualTo("SENT");
    }

    @Test
    void aRepeatedEvent_isSkipped() {
        when(processedEventRepo.insertIfAbsent("notif:BookingConfirmed:evt-1")).thenReturn(0);

        service.processBookingConfirmedEvent(event("jane@example.com"));

        verify(emailGateway, never()).send(anyString(), anyString(), anyString());
        verify(recordRepo, never()).saveAll(anyIterable());
    }

    @Test
    void anEventWithNoAddressOrNoId_isDiscarded() {
        service.processBookingConfirmedEvent(event(" "));
        service.processBookingConfirmedEvent(event(null));
        service.processBookingConfirmedEvent(new BookingConfirmedEvent(null, "BookingConfirmed", "booking-service",
                Instant.now(), event("jane@example.com").payload()));
        service.processBookingConfirmedEvent(new BookingConfirmedEvent("e", "BookingConfirmed", "booking-service",
                Instant.now(), null));

        verify(processedEventRepo, never()).insertIfAbsent(anyString());
        verify(emailGateway, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void withNoEmailChannel_nothingIsSent() {
        NotificationChannelGateway sms = org.mockito.Mockito.mock(NotificationChannelGateway.class);
        when(sms.channel()).thenReturn(NotificationChannelGateway.NotificationChannel.SMS);
        NotificationService smsOnly = new NotificationService(contactRepo, recordRepo, processedEventRepo, List.of(sms));

        smsOnly.processBookingConfirmedEvent(event("jane@example.com"));

        verify(recordRepo, never()).saveAll(anyIterable());
    }

    @Test
    void aSendThatKeepsFailing_isRetriedThenRecordedFailed() {
        when(emailGateway.send(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException("smtp down"));

        service.processBookingConfirmedEvent(event("jane@example.com"));

        verify(emailGateway, times(3)).send(anyString(), anyString(), anyString());
        ArgumentCaptor<NotificationRecord> record = ArgumentCaptor.forClass(NotificationRecord.class);
        verify(recordRepo).save(record.capture());
        assertThat(record.getValue().getStatus()).isEqualTo("FAILED");
    }

    @Test
    void anEventWithoutLinesOrTotal_stillBuildsABody() {
        BookingConfirmedEvent.Payload bare = new BookingConfirmedEvent.Payload("b-2", "a@b.com", "A B", "101",
                "STANDARD", "2030-02-01", "2030-02-02", 1, null, null, null, null, null);

        String body = NotificationService.buildBookingConfirmedBody(bare);

        assertThat(body).contains("Estimated total: ").contains("Booking reference: b-2");
    }

    /** The JSON exactly as booking-service's JsonSerializer writes it (dates as strings, amounts as numbers). */
    @Test
    void theEventJsonFromBookingService_isReadAsIs() throws Exception {
        String json = """
                {"eventId":"e-9","eventType":"BookingConfirmed","sourceService":"booking-service","occurredAt":1796000000.123456789,
                 "payload":{"bookingId":"b-9","guestEmail":"jane@example.com","guestName":"Jane Doe","roomNumber":"106",
                  "roomType":"STANDARD","checkIn":"2030-01-10","checkOut":"2030-01-13","nights":3,"currency":"USD",
                  "lines":[{"costCode":"ROOM","description":"Room charge","amount":417.00},
                           {"costCode":"TAX_OCC","description":"Occupancy tax","amount":25.02}],
                  "subtotal":425.34,"totalTax":50.54,"estimatedTotal":475.88,"somethingNew":true}}
                """;

        BookingConfirmedEvent event = new ObjectMapper().registerModule(new JavaTimeModule())
                .readValue(json, BookingConfirmedEvent.class);

        assertThat(event.payload().lines()).hasSize(2);
        assertThat(event.payload().lines().get(0).amount()).isEqualByComparingTo("417.00");
        assertThat(event.payload().estimatedTotal()).isEqualByComparingTo("475.88");
        assertThat(event.payload().nights()).isEqualTo(3);
    }
}
