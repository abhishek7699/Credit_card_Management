package com.creditcard.booking.integration;

import com.creditcard.booking.controller.dto.ChargeRequest;
import com.creditcard.booking.domain.Booking;
import com.creditcard.booking.domain.BookingStatus;
import com.creditcard.booking.domain.ChargeType;
import com.creditcard.booking.domain.CheckoutAttemptStatus;
import com.creditcard.booking.domain.CheckoutPaymentAttempt;
import com.creditcard.booking.domain.Room;
import com.creditcard.booking.domain.RoomStatus;
import com.creditcard.booking.integration.support.CockroachTestContainer;
import com.creditcard.booking.repository.BookingRepository;
import com.creditcard.booking.repository.ChargeRepository;
import com.creditcard.booking.repository.CheckoutBillLineRepository;
import com.creditcard.booking.repository.CheckoutBillRepository;
import com.creditcard.booking.repository.CheckoutPaymentAttemptRepository;
import com.creditcard.booking.repository.ProcessedEventRepository;
import com.creditcard.booking.repository.RoomRepository;
import com.creditcard.booking.service.BookingService;
import com.creditcard.transaction.grpc.v1.GetTransactionRequest;
import com.creditcard.transaction.grpc.v1.GetTransactionResponse;
import com.creditcard.transaction.grpc.v1.InitiateTransactionRequest;
import com.creditcard.transaction.grpc.v1.InitiateTransactionResponse;
import com.creditcard.transaction.grpc.v1.TransactionServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * When transaction-service refuses the checkout charge (bad card details, Mastercard did not match the card,
 * Mastercard could not be asked), the staff API answers with the reason, the checkout attempt is FAILED at once and
 * the booking is back to CHECKED_IN, so staff can try another card. Real CockroachDB, the real controller and
 * service; only transaction-service is a fake that refuses by card number.
 */
@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.security.test.context.support.WithMockUser(authorities = "ROLE_FRONT_DESK")
@EmbeddedKafka(partitions = 1, topics = {"transaction.status.updated"}, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext
class CheckoutRejectionFlowIT {

    static final String BAD_CARD = "4000000000000101";
    static final String NOT_MATCHED_CARD = "5100000000000102";
    static final String CHECK_DOWN_CARD = "5100000000000103";
    static final String GOOD_CARD = "4111111111111111";

    /** What transaction-service sends, and what booking turns it into for the staff screen. */
    static final String MSG_BAD_CARD = "card_number is not a valid card number";
    static final String MSG_BAD_CARD_FOR_STAFF = "Card number is not a valid card number";
    static final String MSG_NOT_MATCHED = "Card could not be verified with Mastercard. Check the card details or use another card.";
    static final String MSG_CHECK_DOWN = "Card validation is temporarily unavailable. Please retry shortly.";

    static final AtomicInteger INITIATE_CALLS = new AtomicInteger();

    /** Refuses or accepts by card number, the way transaction-service refuses before it creates anything. */
    static class ScriptedTransactionService extends TransactionServiceGrpc.TransactionServiceImplBase {
        @Override
        public void initiateTransaction(InitiateTransactionRequest request,
                                         StreamObserver<InitiateTransactionResponse> responseObserver) {
            INITIATE_CALLS.incrementAndGet();
            switch (request.getCardNumber()) {
                case BAD_CARD -> responseObserver.onError(
                        Status.INVALID_ARGUMENT.withDescription(MSG_BAD_CARD).asRuntimeException());
                case NOT_MATCHED_CARD -> responseObserver.onError(
                        Status.FAILED_PRECONDITION.withDescription(MSG_NOT_MATCHED).asRuntimeException());
                case CHECK_DOWN_CARD -> {
                    Metadata trailers = new Metadata();
                    trailers.put(Metadata.Key.of("x-reject-reason", Metadata.ASCII_STRING_MARSHALLER),
                            "CARD_VALIDATION_UNAVAILABLE");
                    responseObserver.onError(Status.UNAVAILABLE.withDescription(MSG_CHECK_DOWN).asRuntimeException(trailers));
                }
                default -> {
                    responseObserver.onNext(InitiateTransactionResponse.newBuilder()
                            .setTransactionId(UUID.randomUUID().toString()).setStatus("PENDING").build());
                    responseObserver.onCompleted();
                }
            }
        }

        @Override
        public void getTransaction(GetTransactionRequest request, StreamObserver<GetTransactionResponse> responseObserver) {
            responseObserver.onNext(GetTransactionResponse.newBuilder().build());
            responseObserver.onCompleted();
        }
    }

    @TestConfiguration
    static class FakeGrpcConfig {
        private static final String SERVER_NAME = "booking-it-checkout-rejection-transaction-service";

        @Bean(destroyMethod = "shutdownNow")
        Server fakeTransactionServer() throws IOException {
            return InProcessServerBuilder.forName(SERVER_NAME).directExecutor()
                    .addService(new ScriptedTransactionService()).build().start();
        }

        @Bean(destroyMethod = "shutdownNow")
        ManagedChannel fakeTransactionChannel(Server fakeTransactionServer) {
            return InProcessChannelBuilder.forName(SERVER_NAME).directExecutor().build();
        }

        @Bean
        @Primary
        TransactionServiceGrpc.TransactionServiceBlockingStub fakeTransactionServiceBlockingStub(
                ManagedChannel fakeTransactionChannel) {
            return TransactionServiceGrpc.newBlockingStub(fakeTransactionChannel);
        }
    }

    @Container
    static GenericContainer<?> cockroach = CockroachTestContainer.newContainer();

    @DynamicPropertySource
    static void cockroachProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> CockroachTestContainer.jdbcUrl(cockroach));
        registry.add("spring.datasource.username", () -> "root");
        registry.add("spring.datasource.password", () -> "");
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private BookingService bookingService;
    @Autowired
    private RoomRepository roomRepository;
    @Autowired
    private BookingRepository bookingRepository;
    @Autowired
    private ChargeRepository chargeRepository;
    @Autowired
    private CheckoutPaymentAttemptRepository checkoutPaymentAttemptRepository;
    @Autowired
    private ProcessedEventRepository processedEventRepository;
    @Autowired
    private CheckoutBillLineRepository billLineRepository;
    @Autowired
    private CheckoutBillRepository billRepository;

    @BeforeEach
    void resetCalls() {
        INITIATE_CALLS.set(0);
    }

    @AfterEach
    void tearDown() {
        billLineRepository.deleteAll();
        billRepository.deleteAll();
        processedEventRepository.deleteAll();
        checkoutPaymentAttemptRepository.deleteAll();
        chargeRepository.deleteAll();
        bookingRepository.deleteAll();
    }

    private Booking seedCheckedInBookingWithABalance() {
        Room room = new Room();
        room.setRoomNumber("REJ-" + UUID.randomUUID().toString().substring(0, 8));
        room.setRoomType("STANDARD");
        room.setNightlyRate(new BigDecimal("100.00"));
        room.setFloor(98);
        room.setPosition((int) (System.nanoTime() % 1_000_000));
        room.setStatus(RoomStatus.OCCUPIED);
        room = roomRepository.save(room);

        Booking booking = new Booking();
        booking.setRoomId(room.getId());
        booking.setFirstName("Jane");
        booking.setLastName("Doe");
        booking.setGuestPhone("+1-555-0100");
        booking.setCheckIn(LocalDate.of(2026, 12, 1));
        booking.setCheckOut(LocalDate.of(2026, 12, 3));
        booking.setStatus(BookingStatus.CHECKED_IN);
        booking.setLegacyRoomPaymentTransactionId("txn-room-charge-" + UUID.randomUUID());
        booking.setRoomChargeAmount(BigDecimal.ZERO);
        booking = bookingRepository.save(booking);
        bookingService.addCharge(booking.getId(),
                new ChargeRequest(ChargeType.ROOM_SERVICE, "Club sandwich", new BigDecimal("18.50")));
        return booking;
    }

    private static String checkOutBody(String cardNumber) {
        return """
                {"card":{"cardNumber":"%s","expiry":"12/50","cvv":"123","cardholderName":"Jane Doe"}}
                """.formatted(cardNumber);
    }

    private List<CheckoutPaymentAttempt> attemptsOf(Booking booking) {
        return checkoutPaymentAttemptRepository.findAll().stream()
                .filter(a -> a.getBookingId().equals(booking.getId())).toList();
    }

    private BookingStatus statusOf(Booking booking) {
        return bookingRepository.findById(booking.getId()).orElseThrow().getStatus();
    }

    @Test
    void badCardDetails_answer400WithTheMessage_theAttemptIsFailed_andTheBookingIsBackToCheckedIn() throws Exception {
        Booking booking = seedCheckedInBookingWithABalance();

        mockMvc.perform(post("/api/v1/bookings/{id}/check-out", booking.getId())
                        .contentType(MediaType.APPLICATION_JSON).content(checkOutBody(BAD_CARD)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(MSG_BAD_CARD_FOR_STAFF));

        assertThat(INITIATE_CALLS.get()).isEqualTo(1);
        assertThat(attemptsOf(booking)).singleElement()
                .satisfies(a -> assertThat(a.getStatus()).isEqualTo(CheckoutAttemptStatus.FAILED));
        assertThat(statusOf(booking)).isEqualTo(BookingStatus.CHECKED_IN);
    }

    @Test
    void aCardMastercardDidNotMatch_answers402WithTheMessage_theAttemptIsFailed_andStaffCanTryAnotherCard() throws Exception {
        Booking booking = seedCheckedInBookingWithABalance();

        mockMvc.perform(post("/api/v1/bookings/{id}/check-out", booking.getId())
                        .contentType(MediaType.APPLICATION_JSON).content(checkOutBody(NOT_MATCHED_CARD)))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.error").value(MSG_NOT_MATCHED));

        assertThat(attemptsOf(booking)).singleElement()
                .satisfies(a -> assertThat(a.getStatus()).isEqualTo(CheckoutAttemptStatus.FAILED));
        assertThat(statusOf(booking)).isEqualTo(BookingStatus.CHECKED_IN);

        // Another card: a new attempt (so a new idempotency key), and this one goes through.
        mockMvc.perform(post("/api/v1/bookings/{id}/check-out", booking.getId())
                        .contentType(MediaType.APPLICATION_JSON).content(checkOutBody(GOOD_CARD)))
                .andExpect(status().isOk());

        List<CheckoutPaymentAttempt> attempts = attemptsOf(booking);
        assertThat(attempts).hasSize(2);
        assertThat(attempts).extracting(CheckoutPaymentAttempt::getStatus)
                .containsExactlyInAnyOrder(CheckoutAttemptStatus.FAILED, CheckoutAttemptStatus.PENDING);
        assertThat(attempts.get(0).getId()).isNotEqualTo(attempts.get(1).getId());
        assertThat(statusOf(booking)).isEqualTo(BookingStatus.CHECKOUT_PENDING);
    }

    // ---- clicking check-out again while an attempt is PENDING can never start a second charge ----

    @Test
    void clickingCheckOutAgainWhileAnAttemptIsPending_isRefused_andStartsNoSecondCharge() throws Exception {
        Booking booking = seedCheckedInBookingWithABalance();

        mockMvc.perform(post("/api/v1/bookings/{id}/check-out", booking.getId())
                        .contentType(MediaType.APPLICATION_JSON).content(checkOutBody(GOOD_CARD)))
                .andExpect(status().isOk());
        assertThat(statusOf(booking)).isEqualTo(BookingStatus.CHECKOUT_PENDING);

        // The second click arrives while the first attempt is still PENDING (its outcome has not come back).
        mockMvc.perform(post("/api/v1/bookings/{id}/check-out", booking.getId())
                        .contentType(MediaType.APPLICATION_JSON).content(checkOutBody(GOOD_CARD)))
                .andExpect(status().isConflict());

        assertThat(INITIATE_CALLS.get()).as("the payment service was asked to charge once").isEqualTo(1);
        assertThat(attemptsOf(booking)).singleElement()
                .satisfies(a -> assertThat(a.getStatus()).isEqualTo(CheckoutAttemptStatus.PENDING));
    }

    @Test
    void twoCheckOutsAtTheSameInstant_startExactlyOneCharge() throws Exception {
        Booking booking = seedCheckedInBookingWithABalance();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        try {
            java.util.concurrent.Callable<Integer> click = () -> {
                go.await();
                // @WithMockUser is thread-local and these run on pool threads, so each click carries its own identity.
                return mockMvc.perform(post("/api/v1/bookings/{id}/check-out", booking.getId())
                                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                        .user("front-desk").authorities(
                                                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_FRONT_DESK")))
                                .contentType(MediaType.APPLICATION_JSON).content(checkOutBody(GOOD_CARD)))
                        .andReturn().getResponse().getStatus();
            };
            java.util.concurrent.Future<Integer> first = pool.submit(click);
            java.util.concurrent.Future<Integer> second = pool.submit(click);
            go.countDown();

            List<Integer> statuses = List.of(first.get(30, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(30, java.util.concurrent.TimeUnit.SECONDS)).stream().sorted().toList();

            assertThat(statuses).as("one click wins, the other is refused").containsExactly(200, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(INITIATE_CALLS.get()).as("exactly one charge was started").isEqualTo(1);
        assertThat(attemptsOf(booking)).as("exactly one checkout attempt exists").hasSize(1);
    }

    @Test
    void mastercardUnavailable_answers503WithTheMessage_isNotRetried_andTheAttemptIsFailed() throws Exception {
        Booking booking = seedCheckedInBookingWithABalance();

        mockMvc.perform(post("/api/v1/bookings/{id}/check-out", booking.getId())
                        .contentType(MediaType.APPLICATION_JSON).content(checkOutBody(CHECK_DOWN_CARD)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value(MSG_CHECK_DOWN));

        assertThat(INITIATE_CALLS.get()).as("a validation outage is not retried like a lost call").isEqualTo(1);
        assertThat(attemptsOf(booking)).singleElement()
                .satisfies(a -> assertThat(a.getStatus()).isEqualTo(CheckoutAttemptStatus.FAILED));
        assertThat(statusOf(booking)).isEqualTo(BookingStatus.CHECKED_IN);
    }
}
