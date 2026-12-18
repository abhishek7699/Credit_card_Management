package com.creditcard.booking.service;

import com.creditcard.booking.controller.dto.CardDetails;
import com.creditcard.booking.domain.Booking;
import com.creditcard.booking.domain.BookingStatus;
import com.creditcard.booking.domain.Charge;
import com.creditcard.booking.domain.CheckoutAttemptStatus;
import com.creditcard.booking.domain.CheckoutPaymentAttempt;
import com.creditcard.booking.exception.CheckoutRejectedException;
import com.creditcard.booking.grpc.IdempotencyKeyClientInterceptor;
import com.creditcard.booking.repository.BookingRepository;
import com.creditcard.booking.repository.BookingRoomNightRepository;
import com.creditcard.booking.repository.ChargeRepository;
import com.creditcard.booking.repository.CheckoutPaymentAttemptRepository;
import com.creditcard.booking.repository.ProcessedEventRepository;
import com.creditcard.booking.repository.RoomRepository;
import com.creditcard.booking.repository.UnmatchedPaymentOutcomeRepository;
import com.creditcard.transaction.grpc.v1.InitiateTransactionRequest;
import com.creditcard.transaction.grpc.v1.InitiateTransactionResponse;
import com.creditcard.transaction.grpc.v1.TransactionServiceGrpc;
import io.grpc.ClientInterceptors;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link BookingService#checkOut} calls the gRPC stub chain directly when the balance due is
 * greater than zero. A bare Mockito mock of the stub can't exercise that path (grpc-java's
 * {@code withDeadlineAfter} is final), so a real in-process server records what booking actually
 * sends: the idempotency key on each call and how many calls it made.
 */
@ExtendWith(MockitoExtension.class)
class BookingServiceCheckOutTest {

    private static final Metadata.Key<String> KEY_HEADER =
            Metadata.Key.of("idempotency-key", Metadata.ASCII_STRING_MARSHALLER);

    @Mock
    private BookingRepository bookingRepository;
    @Mock
    private RoomRepository roomRepository;
    @Mock
    private BookingRoomNightRepository bookingRoomNightRepository;
    @Mock
    private ProcessedEventRepository processedEventRepository;
    @Mock
    private ChargeRepository chargeRepository;
    @Mock
    private CheckoutPaymentAttemptRepository checkoutPaymentAttemptRepository;
    @Mock
    private IdempotencyKeyService idempotencyKeyService;
    @Mock
    private UnmatchedPaymentOutcomeRepository unmatchedPaymentOutcomeRepository;

    private Server fakeServer;
    private ManagedChannel managedChannel;

    /** Idempotency keys seen by the fake server, one per call, in call order. */
    private final List<String> keysSeen = new CopyOnWriteArrayList<>();

    @AfterEach
    void tearDown() {
        if (managedChannel != null) {
            managedChannel.shutdownNow();
        }
        if (fakeServer != null) {
            fakeServer.shutdownNow();
        }
    }

    /** Starts the fake transaction-service and returns a stub built the way production builds it. */
    private TransactionServiceGrpc.TransactionServiceBlockingStub startFakeTransactionService(
            TransactionServiceGrpc.TransactionServiceImplBase impl) throws Exception {
        String name = "booking-checkout-test-" + UUID.randomUUID();
        ServerInterceptor recordKey = new ServerInterceptor() {
            @Override
            public <Req, Resp> ServerCall.Listener<Req> interceptCall(ServerCall<Req, Resp> call, Metadata headers,
                                                                      ServerCallHandler<Req, Resp> next) {
                keysSeen.add(String.valueOf(headers.get(KEY_HEADER)));
                return next.startCall(call, headers);
            }
        };
        fakeServer = InProcessServerBuilder.forName(name).directExecutor()
                .addService(ServerInterceptors.intercept(impl, recordKey)).build().start();
        managedChannel = InProcessChannelBuilder.forName(name).directExecutor().build();
        return TransactionServiceGrpc.newBlockingStub(
                ClientInterceptors.intercept(managedChannel, new IdempotencyKeyClientInterceptor()));
    }

    /** The bill store the ledger writes the itemized bill to. */
    private final BillStore ledgerBillStore = org.mockito.Mockito.mock(BillStore.class);

    private BookingService serviceWith(TransactionServiceGrpc.TransactionServiceBlockingStub stub) {
        CheckoutPaymentLedger ledger = new CheckoutPaymentLedger(bookingRepository, roomRepository,
                checkoutPaymentAttemptRepository, unmatchedPaymentOutcomeRepository, ledgerBillStore);
        return new BookingService(bookingRepository, roomRepository, bookingRoomNightRepository,
                processedEventRepository, chargeRepository, checkoutPaymentAttemptRepository, stub,
                idempotencyKeyService, ledger, "HOTEL-001", new GuestIdentityPolicy(18),
                new BillCalculator(new BillingProperties()), org.mockito.Mockito.mock(BillStore.class));
    }

    /** {@code legacyRoomPaymentTransactionId} is set and the room cost is zero, so the balance is exactly
     *  the charge amount these tests care about. */
    private static Booking checkedInBooking(UUID bookingId) {
        Booking booking = new Booking();
        ReflectionTestUtils.setField(booking, "id", bookingId);
        booking.setRoomId(UUID.randomUUID());
        booking.setFirstName("Jane");
        booking.setLastName("Doe");
        booking.setGuestPhone("+1-555-0100");
        booking.setCheckIn(LocalDate.of(2026, 11, 1));
        booking.setCheckOut(LocalDate.of(2026, 11, 3));
        booking.setStatus(BookingStatus.CHECKED_IN);
        booking.setLegacyRoomPaymentTransactionId("txn-legacy-checkout-test");
        // No room cost, so the bill is just the extras the tests add: no service fee or tax on them.
        booking.setRoomChargeAmount(BigDecimal.ZERO);
        return booking;
    }

    private static Charge charge(String amount) {
        Charge charge = new Charge();
        charge.setType(com.creditcard.booking.domain.ChargeType.MINIBAR);
        charge.setDescription("Minibar");
        charge.setAmount(new BigDecimal(amount));
        return charge;
    }

    /** Gives every saved attempt the given id, the way the database would assign it. */
    private void assignAttemptId(UUID attemptId) {
        when(checkoutPaymentAttemptRepository.save(any())).thenAnswer(inv -> {
            CheckoutPaymentAttempt attempt = inv.getArgument(0);
            ReflectionTestUtils.setField(attempt, "id", attemptId);
            return attempt;
        });
    }

    private void stubCheckedInBooking(UUID bookingId) {
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(checkedInBooking(bookingId)));
        when(chargeRepository.findByBookingIdOrderByCreatedAtAsc(bookingId)).thenReturn(List.of(charge("24.50")));
        when(bookingRepository.updateStatusIfCurrent(bookingId, BookingStatus.CHECKOUT_PENDING, BookingStatus.CHECKED_IN))
                .thenReturn(1);
    }

    private static final CardDetails CARD = new CardDetails("4111111111111111", "12/30", "123", "Jane Doe");

    @Test
    void balanceDue_authorizationSucceeds_linksTheTransactionAndMovesToCheckoutPending() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        BookingService service = serviceWith(startFakeTransactionService(new TransactionServiceGrpc.TransactionServiceImplBase() {
            @Override
            public void initiateTransaction(InitiateTransactionRequest request,
                                            StreamObserver<InitiateTransactionResponse> responseObserver) {
                responseObserver.onNext(InitiateTransactionResponse.newBuilder()
                        .setTransactionId("txn-checkout-success").setStatus("PENDING").build());
                responseObserver.onCompleted();
            }
        }));
        stubCheckedInBooking(bookingId);
        assignAttemptId(attemptId);

        service.checkOut(bookingId, CARD);

        ArgumentCaptorHolder saved = new ArgumentCaptorHolder();
        verify(checkoutPaymentAttemptRepository, atLeastOnce()).save(saved.capture());
        assertThat(saved.value().getAmount()).isEqualByComparingTo(new BigDecimal("25.97"));
        assertThat(saved.value().getStatus()).isEqualTo(CheckoutAttemptStatus.PENDING);
        verify(checkoutPaymentAttemptRepository).linkTransactionIfAbsent(attemptId, "txn-checkout-success");
        assertThat(keysSeen).containsExactly(attemptId.toString());
    }

    /** The amount sent to the payment service, the amount on the attempt and the stored bill's grand total are one number. */
    @Test
    void theAmountCharged_isTheBillGrandTotal_andTheStoredBillMatchesIt() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        java.util.concurrent.atomic.AtomicReference<String> sentToPayment = new java.util.concurrent.atomic.AtomicReference<>();
        BookingService service = serviceWith(startFakeTransactionService(new TransactionServiceGrpc.TransactionServiceImplBase() {
            @Override
            public void initiateTransaction(InitiateTransactionRequest request,
                                            StreamObserver<InitiateTransactionResponse> responseObserver) {
                sentToPayment.set(request.getAmount());
                responseObserver.onNext(InitiateTransactionResponse.newBuilder()
                        .setTransactionId("txn-bill").setStatus("PENDING").build());
                responseObserver.onCompleted();
            }
        }));
        Booking booking = checkedInBooking(bookingId);
        booking.setRoomChargeAmount(new BigDecimal("238.00"));           // 2 nights at 119.00
        booking.setLegacyRoomPaymentTransactionId(null);                 // a normal stay: nothing was paid at booking
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(chargeRepository.findByBookingIdOrderByCreatedAtAsc(bookingId)).thenReturn(List.of(charge("24.50")));
        when(bookingRepository.updateStatusIfCurrent(bookingId, BookingStatus.CHECKOUT_PENDING, BookingStatus.CHECKED_IN))
                .thenReturn(1);
        assignAttemptId(attemptId);

        service.checkOut(bookingId, CARD);

        org.mockito.ArgumentCaptor<Bill> storedBill = org.mockito.ArgumentCaptor.forClass(Bill.class);
        verify(ledgerBillStore).save(org.mockito.ArgumentMatchers.eq(bookingId), org.mockito.ArgumentMatchers.eq(attemptId),
                storedBill.capture());
        ArgumentCaptorHolder attempt = new ArgumentCaptorHolder();
        verify(checkoutPaymentAttemptRepository, atLeastOnce()).save(attempt.capture());

        assertThat(storedBill.getValue().grandTotal()).isEqualTo(new BigDecimal("297.58"));   // 238.00 + 4.76 + 24.50 + 30.32 tax
        assertThat(attempt.value().getAmount()).isEqualByComparingTo(storedBill.getValue().grandTotal());
        assertThat(new BigDecimal(sentToPayment.get())).isEqualByComparingTo(storedBill.getValue().grandTotal());
        assertThat(sentToPayment.get()).isEqualTo("297.58");
    }

    /**
     * The checkout charge always passes the payment core's amount rules (transaction-service CardInputChecks):
     * greater than 0, at most 2 decimal places, at most 50000.00, and a 3-letter uppercase currency in the allowed
     * list (USD). A zero balance never reaches the payment core at all (see the zero-balance test).
     */
    @Test
    void theCheckoutCharge_alwaysObeysThePaymentCoresAmountAndCurrencyRules() throws Exception {
        UUID bookingId = UUID.randomUUID();
        java.util.concurrent.atomic.AtomicReference<InitiateTransactionRequest> sent = new java.util.concurrent.atomic.AtomicReference<>();
        BookingService service = serviceWith(startFakeTransactionService(new TransactionServiceGrpc.TransactionServiceImplBase() {
            @Override
            public void initiateTransaction(InitiateTransactionRequest request,
                                            StreamObserver<InitiateTransactionResponse> responseObserver) {
                sent.set(request);
                responseObserver.onNext(InitiateTransactionResponse.newBuilder()
                        .setTransactionId("txn-rules").setStatus("PENDING").build());
                responseObserver.onCompleted();
            }
        }));
        Booking booking = checkedInBooking(bookingId);
        booking.setRoomChargeAmount(new BigDecimal("238.00"));
        booking.setLegacyRoomPaymentTransactionId(null);
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(chargeRepository.findByBookingIdOrderByCreatedAtAsc(bookingId)).thenReturn(List.of(charge("24.50")));
        when(bookingRepository.updateStatusIfCurrent(bookingId, BookingStatus.CHECKOUT_PENDING, BookingStatus.CHECKED_IN))
                .thenReturn(1);
        assignAttemptId(UUID.randomUUID());

        service.checkOut(bookingId, CARD);

        BigDecimal amount = new BigDecimal(sent.get().getAmount());
        assertThat(amount.signum()).isGreaterThan(0);                                       // greater than 0
        assertThat(amount.stripTrailingZeros().scale()).isLessThanOrEqualTo(2);             // at most 2 decimal places
        assertThat(amount).isLessThanOrEqualTo(new BigDecimal("50000.00"));                 // within the default maximum
        assertThat(sent.get().getCurrencyCode()).matches("[A-Z]{3}").isEqualTo("USD");      // allowed by default
    }

    @Test
    void processedButReplyLost_isRetriedWithTheSameKey_andCreatesOneTransaction() throws Exception {
        // The fake transaction-service processes the first call (it records a transaction under the
        // key) but its reply is lost, so the caller sees UNAVAILABLE. The retry reuses the same key and
        // must get the same transaction back, not create a second one.
        UUID bookingId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        Map<String, String> transactionsByKey = new ConcurrentHashMap<>();
        AtomicInteger calls = new AtomicInteger();
        BookingService service = serviceWith(startFakeTransactionService(new TransactionServiceGrpc.TransactionServiceImplBase() {
            @Override
            public void initiateTransaction(InitiateTransactionRequest request,
                                            StreamObserver<InitiateTransactionResponse> responseObserver) {
                String key = keysSeen.get(keysSeen.size() - 1);
                String transactionId = transactionsByKey.computeIfAbsent(key, k -> UUID.randomUUID().toString());
                if (calls.incrementAndGet() == 1) {
                    responseObserver.onError(Status.UNAVAILABLE.withDescription("reply lost after processing").asRuntimeException());
                    return;
                }
                responseObserver.onNext(InitiateTransactionResponse.newBuilder()
                        .setTransactionId(transactionId).setStatus("PENDING").build());
                responseObserver.onCompleted();
            }
        }));
        stubCheckedInBooking(bookingId);
        assignAttemptId(attemptId);

        service.checkOut(bookingId, CARD);

        assertThat(calls.get()).isEqualTo(2);
        assertThat(keysSeen).containsExactly(attemptId.toString(), attemptId.toString());
        assertThat(transactionsByKey).hasSize(1);
        verify(checkoutPaymentAttemptRepository).linkTransactionIfAbsent(attemptId,
                transactionsByKey.get(attemptId.toString()));
    }

    @Test
    void transactionServiceStaysUnavailable_retriesAFixedNumberOfTimes_andLeavesTheAttemptUnlinked() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        BookingService service = serviceWith(startFakeTransactionService(new TransactionServiceGrpc.TransactionServiceImplBase() {
            @Override
            public void initiateTransaction(InitiateTransactionRequest request,
                                            StreamObserver<InitiateTransactionResponse> responseObserver) {
                calls.incrementAndGet();
                responseObserver.onError(Status.UNAVAILABLE.withDescription("down").asRuntimeException());
            }
        }));
        stubCheckedInBooking(bookingId);
        assignAttemptId(attemptId);

        service.checkOut(bookingId, CARD);

        assertThat(calls.get()).isEqualTo(3);
        assertThat(keysSeen).allMatch(attemptId.toString()::equals);
        verify(checkoutPaymentAttemptRepository, never()).linkTransactionIfAbsent(any(), any());
    }

    // ---- rejections by transaction-service: the attempt is failed right away and the reason is returned ----

    private BookingService serviceThatIsRejectedWith(StatusRuntimeException rejection, AtomicInteger calls) throws Exception {
        return serviceWith(startFakeTransactionService(new TransactionServiceGrpc.TransactionServiceImplBase() {
            @Override
            public void initiateTransaction(InitiateTransactionRequest request,
                                            StreamObserver<InitiateTransactionResponse> responseObserver) {
                calls.incrementAndGet();
                responseObserver.onError(rejection);
            }
        }));
    }

    /** What marking the attempt FAILED does: the attempt goes PENDING -> FAILED, the booking CHECKOUT_PENDING -> CHECKED_IN. */
    private void expectAttemptFailedAndBookingReleased(UUID attemptId, UUID bookingId) {
        when(checkoutPaymentAttemptRepository.updateStatusIfCurrent(
                attemptId, CheckoutAttemptStatus.FAILED, CheckoutAttemptStatus.PENDING)).thenReturn(1);
        when(bookingRepository.updateStatusIfCurrent(bookingId, BookingStatus.CHECKED_IN, BookingStatus.CHECKOUT_PENDING))
                .thenReturn(1);
    }

    private void assertRejectedAndFailedRightAway(StatusRuntimeException rejection, CheckoutRejectedException.Kind kind,
                                                  String message) throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        BookingService service = serviceThatIsRejectedWith(rejection, calls);
        stubCheckedInBooking(bookingId);
        assignAttemptId(attemptId);
        expectAttemptFailedAndBookingReleased(attemptId, bookingId);

        assertThatThrownBy(() -> service.checkOut(bookingId, CARD))
                .isInstanceOfSatisfying(CheckoutRejectedException.class, e -> {
                    assertThat(e.getKind()).isEqualTo(kind);
                    assertThat(e.getMessage()).isEqualTo(message);
                });

        assertThat(calls.get()).as("a rejection is never retried").isEqualTo(1);
        verify(checkoutPaymentAttemptRepository).updateStatusIfCurrent(
                attemptId, CheckoutAttemptStatus.FAILED, CheckoutAttemptStatus.PENDING);
        verify(bookingRepository).updateStatusIfCurrent(bookingId, BookingStatus.CHECKED_IN, BookingStatus.CHECKOUT_PENDING);
        verify(checkoutPaymentAttemptRepository, never()).linkTransactionIfAbsent(any(), any());
    }

    @Test
    void badCardDetails_failTheAttemptAtOnce_andTheMessageIsReturned() throws Exception {
        assertRejectedAndFailedRightAway(
                Status.INVALID_ARGUMENT.withDescription("card_number is not a valid card number").asRuntimeException(),
                CheckoutRejectedException.Kind.CARD_INVALID, "Card number is not a valid card number");
    }

    @Test
    void theCardCheckWording_isMadeReadableForStaff() {
        assertThat(BookingService.readable("card_number must be 13-19 digits")).isEqualTo("Card number must be 13-19 digits");
        assertThat(BookingService.readable("card_number is not a valid card number")).isEqualTo("Card number is not a valid card number");
        assertThat(BookingService.readable("card_expiry must be in MM/YY format")).isEqualTo("Card expiry must be in MM/YY format");
        assertThat(BookingService.readable("card_expiry is in the past")).isEqualTo("Card expiry is in the past");
        assertThat(BookingService.readable("cvv must be 3 or 4 digits")).isEqualTo("CVV must be 3 or 4 digits");
        assertThat(BookingService.readable("cardholder_name is required")).isEqualTo("Cardholder name is required");
        assertThat(BookingService.readable("amount must be a valid decimal number")).isEqualTo("Amount must be a valid decimal number");
    }

    @Test
    void aCardMastercardDidNotMatch_failsTheAttemptAtOnce_andTheMessageIsReturned() throws Exception {
        assertRejectedAndFailedRightAway(
                Status.FAILED_PRECONDITION.withDescription("Card could not be verified with Mastercard.").asRuntimeException(),
                CheckoutRejectedException.Kind.CARD_NOT_VERIFIED, "Card could not be verified with Mastercard.");
    }

    @Test
    void mastercardUnavailable_failsTheAttemptAtOnce_isNotRetried_andTheMessageIsReturned() throws Exception {
        Metadata trailers = new Metadata();
        trailers.put(BookingService.REJECT_REASON, BookingService.CARD_VALIDATION_UNAVAILABLE);
        assertRejectedAndFailedRightAway(
                Status.UNAVAILABLE.withDescription("Card validation is temporarily unavailable. Please retry shortly.")
                        .asRuntimeException(trailers),
                CheckoutRejectedException.Kind.CARD_CHECK_UNAVAILABLE,
                "Card validation is temporarily unavailable. Please retry shortly.");
    }

    @Test
    void aRejectionWithoutADescription_stillReturnsAClearMessage() throws Exception {
        assertRejectedAndFailedRightAway(Status.INVALID_ARGUMENT.asRuntimeException(),
                CheckoutRejectedException.Kind.CARD_INVALID, "The card details are not valid.");
    }

    @Test
    void aNotMatchedRejectionWithoutADescription_hasADefaultMessage() throws Exception {
        assertRejectedAndFailedRightAway(Status.FAILED_PRECONDITION.asRuntimeException(),
                CheckoutRejectedException.Kind.CARD_NOT_VERIFIED,
                "The card could not be verified. Check the card details or use another card.");
    }

    @Test
    void anUnavailableRejectionWithoutADescription_hasADefaultMessage() throws Exception {
        Metadata trailers = new Metadata();
        trailers.put(BookingService.REJECT_REASON, BookingService.CARD_VALIDATION_UNAVAILABLE);
        assertRejectedAndFailedRightAway(Status.UNAVAILABLE.asRuntimeException(trailers),
                CheckoutRejectedException.Kind.CARD_CHECK_UNAVAILABLE,
                "The card could not be checked right now. Please try again in a moment.");
    }

    @Test
    void anUnavailableWithADifferentReason_isStillRetriedAsBefore() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        Metadata trailers = new Metadata();
        trailers.put(BookingService.REJECT_REASON, "SOMETHING_ELSE");
        BookingService service = serviceThatIsRejectedWith(Status.UNAVAILABLE.asRuntimeException(trailers), calls);
        stubCheckedInBooking(bookingId);
        assignAttemptId(attemptId);

        service.checkOut(bookingId, CARD);

        assertThat(calls.get()).isEqualTo(3);
        verify(checkoutPaymentAttemptRepository, never()).updateStatusIfCurrent(any(), any(), any());
    }

    /** After an earlier call got no reply, a rejection is not proof that nothing was created: the earlier call may
     *  still be finishing. The attempt stays PENDING for the sweep; staff still get the reason. */
    @Test
    void aRejectionAfterAnEarlierCallGotNoReply_leavesTheAttemptPending_butReturnsTheMessage() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        BookingService service = serviceWith(startFakeTransactionService(new TransactionServiceGrpc.TransactionServiceImplBase() {
            @Override
            public void initiateTransaction(InitiateTransactionRequest request,
                                            StreamObserver<InitiateTransactionResponse> responseObserver) {
                if (calls.incrementAndGet() == 1) {
                    responseObserver.onError(Status.UNAVAILABLE.withDescription("no reply").asRuntimeException());
                } else {
                    responseObserver.onError(Status.FAILED_PRECONDITION
                            .withDescription("Card could not be verified with Mastercard.").asRuntimeException());
                }
            }
        }));
        stubCheckedInBooking(bookingId);
        assignAttemptId(attemptId);

        assertThatThrownBy(() -> service.checkOut(bookingId, CARD))
                .isInstanceOfSatisfying(CheckoutRejectedException.class,
                        e -> assertThat(e.getMessage()).isEqualTo("Card could not be verified with Mastercard."));

        assertThat(calls.get()).isEqualTo(2);
        assertThat(keysSeen).containsExactly(attemptId.toString(), attemptId.toString());
        verify(checkoutPaymentAttemptRepository, never()).updateStatusIfCurrent(any(), any(), any());
        verify(bookingRepository, never()).updateStatusIfCurrent(bookingId, BookingStatus.CHECKED_IN, BookingStatus.CHECKOUT_PENDING);
    }

    // ---- timeouts: a retry after a SLOW first call reuses the key and ends with exactly one transaction ----

    /** The fake transaction-service on its own threads, so a slow handler does not block the caller's own deadline. */
    private TransactionServiceGrpc.TransactionServiceBlockingStub startSlowCapableFakeTransactionService(
            TransactionServiceGrpc.TransactionServiceImplBase impl) throws Exception {
        String name = "booking-checkout-slow-test-" + UUID.randomUUID();
        ServerInterceptor recordKey = new ServerInterceptor() {
            @Override
            public <Req, Resp> ServerCall.Listener<Req> interceptCall(ServerCall<Req, Resp> call, Metadata headers,
                                                                      ServerCallHandler<Req, Resp> next) {
                keysSeen.add(String.valueOf(headers.get(KEY_HEADER)));
                return next.startCall(call, headers);
            }
        };
        fakeServer = InProcessServerBuilder.forName(name)
                .executor(java.util.concurrent.Executors.newCachedThreadPool(runnable -> {
                    Thread thread = new Thread(runnable);
                    thread.setDaemon(true);
                    return thread;
                }))
                .addService(ServerInterceptors.intercept(impl, recordKey)).build().start();
        managedChannel = InProcessChannelBuilder.forName(name).directExecutor().build();
        return TransactionServiceGrpc.newBlockingStub(
                ClientInterceptors.intercept(managedChannel, new IdempotencyKeyClientInterceptor()));
    }

    @Test
    void aRetryAfterASlowFirstCall_reusesTheSameKey_andEndsWithExactlyOneTransaction() throws Exception {
        // The first call goes past booking's deadline (1 s here; 5 s in production) but the fake, like the real
        // transaction-service, records the transaction under the key and carries on. Booking retries with the same
        // key and must be handed that same transaction, never a second one.
        UUID bookingId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        Map<String, String> transactionsByKey = new ConcurrentHashMap<>();
        AtomicInteger calls = new AtomicInteger();
        BookingService service = serviceWith(startSlowCapableFakeTransactionService(new TransactionServiceGrpc.TransactionServiceImplBase() {
            @Override
            public void initiateTransaction(InitiateTransactionRequest request,
                                            StreamObserver<InitiateTransactionResponse> responseObserver) {
                String key = keysSeen.get(keysSeen.size() - 1);
                String transactionId = transactionsByKey.computeIfAbsent(key, k -> UUID.randomUUID().toString());
                if (calls.incrementAndGet() == 1) {
                    try {
                        Thread.sleep(2500);   // slower than booking's deadline
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                try {
                    responseObserver.onNext(InitiateTransactionResponse.newBuilder()
                            .setTransactionId(transactionId).setStatus("PENDING").build());
                    responseObserver.onCompleted();
                } catch (RuntimeException callerGaveUp) {
                    // The first call's caller already hit its deadline and cancelled this call.
                }
            }
        }));
        ReflectionTestUtils.setField(service, "transactionCallDeadlineSeconds", 1L);
        stubCheckedInBooking(bookingId);
        assignAttemptId(attemptId);

        service.checkOut(bookingId, CARD);

        assertThat(calls.get()).as("the first call timed out and was retried once").isEqualTo(2);
        assertThat(keysSeen).containsExactly(attemptId.toString(), attemptId.toString());
        assertThat(transactionsByKey).as("exactly one transaction exists for the attempt").hasSize(1);
        verify(checkoutPaymentAttemptRepository).linkTransactionIfAbsent(attemptId, transactionsByKey.get(attemptId.toString()));
        verify(checkoutPaymentAttemptRepository, never()).updateStatusIfCurrent(any(), any(), any());
    }

    @Test
    void theCallDeadlineIsConfigAndDefaultsToFiveSeconds() throws Exception {
        BookingService service = serviceWith(startFakeTransactionService(new TransactionServiceGrpc.TransactionServiceImplBase() { }));
        assertThat(ReflectionTestUtils.getField(service, "transactionCallDeadlineSeconds")).isEqualTo(5L);
    }

    /** Captures the attempt passed to save, keeping the first one. */
    private static final class ArgumentCaptorHolder {
        private final org.mockito.ArgumentCaptor<CheckoutPaymentAttempt> captor =
                org.mockito.ArgumentCaptor.forClass(CheckoutPaymentAttempt.class);

        CheckoutPaymentAttempt capture() {
            return captor.capture();
        }

        CheckoutPaymentAttempt value() {
            return captor.getValue();
        }
    }
}
