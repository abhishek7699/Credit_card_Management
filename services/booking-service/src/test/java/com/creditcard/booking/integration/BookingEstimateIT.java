package com.creditcard.booking.integration;

import com.creditcard.booking.controller.dto.BillResponse;
import com.creditcard.booking.controller.dto.PublicEstimateResponse;
import com.creditcard.booking.domain.Booking;
import com.creditcard.booking.domain.BookingStatus;
import com.creditcard.booking.domain.Room;
import com.creditcard.booking.integration.support.CockroachTestContainer;
import com.creditcard.booking.repository.BookingRepository;
import com.creditcard.booking.repository.RoomRepository;
import com.creditcard.booking.service.BookingService;
import com.creditcard.booking.service.OnlineBookingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The guest's price estimate is the checkout bill: for room 106 (139.00 a night, from the seeded rooms) over
 * three nights, the estimate has the same lines, amounts and total as the bill checkout works out for the
 * same stay with no extras. Both come from the one BillCalculator.
 */
@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext
class BookingEstimateIT {

    @Container
    static GenericContainer<?> cockroach = CockroachTestContainer.newContainer();

    @DynamicPropertySource
    static void cockroachProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> CockroachTestContainer.jdbcUrl(cockroach));
        registry.add("spring.datasource.username", () -> "root");
        registry.add("spring.datasource.password", () -> "");
        // See CheckInFlowIT's identical property for why this is needed here.
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:9092");
    }

    @Autowired
    private OnlineBookingService onlineBookingService;
    @Autowired
    private BookingService bookingService;
    @Autowired
    private RoomRepository roomRepository;
    @Autowired
    private BookingRepository bookingRepository;

    @AfterEach
    void tearDown() {
        bookingRepository.deleteAll();
    }

    @Test
    void room106ThreeNights_estimateMatchesTheCheckoutBillWithNoExtras() {
        Room room = roomRepository.findAll().stream()
                .filter(r -> "106".equals(r.getRoomNumber())).findFirst().orElseThrow();
        assertThat(room.getNightlyRate()).isEqualByComparingTo("139.00");
        LocalDate checkIn = LocalDate.now().plusDays(10);
        LocalDate checkOut = checkIn.plusDays(3);

        PublicEstimateResponse estimate = onlineBookingService.estimate(room.getId(), checkIn, checkOut, LocalDate.now());

        assertThat(estimate.estimate().lines()).extracting(BillResponse.Line::costCode)
                .containsExactly("ROOM", "SVC", "TAX_SALES", "TAX_OCC");
        assertThat(estimate.estimate().lines()).extracting(BillResponse.Line::amount)
                .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .containsExactly(new BigDecimal("417.00"), new BigDecimal("8.34"),
                        new BigDecimal("25.52"), new BigDecimal("25.02"));
        assertThat(estimate.estimate().estimatedTotal()).isEqualByComparingTo("475.88");

        // The same stay, booked the way BookingService books it (room charge = rate x nights), no extras.
        Booking booking = new Booking();
        booking.setRoomId(room.getId());
        booking.setFirstName("Jane");
        booking.setLastName("Doe");
        booking.setGuestPhone("+1-555-0100");
        booking.setCheckIn(checkIn);
        booking.setCheckOut(checkOut);
        booking.setStatus(BookingStatus.CHECKED_IN);
        booking.setRoomChargeAmount(room.getNightlyRate().multiply(BigDecimal.valueOf(3)));
        booking = bookingRepository.save(booking);

        BillResponse bill = bookingService.getBill(booking.getId());

        assertThat(bill.lines()).isEqualTo(estimate.estimate().lines());
        assertThat(bill.subtotal()).isEqualByComparingTo(estimate.estimate().subtotal());
        assertThat(bill.totalTax()).isEqualByComparingTo(estimate.estimate().totalTax());
        assertThat(bill.grandTotal()).isEqualByComparingTo(estimate.estimate().estimatedTotal());
    }
}
