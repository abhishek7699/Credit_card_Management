package com.creditcard.booking.service;

import com.creditcard.booking.controller.dto.BillResponse;
import com.creditcard.booking.controller.dto.BookingRequest;
import com.creditcard.booking.controller.dto.CardDetails;
import com.creditcard.booking.controller.dto.ChargeRequest;
import com.creditcard.booking.domain.Booking;
import com.creditcard.booking.domain.BookingRoomNight;
import com.creditcard.booking.domain.BookingSource;
import com.creditcard.booking.domain.BookingStatus;
import com.creditcard.booking.domain.Charge;
import com.creditcard.booking.domain.CheckoutAttemptStatus;
import com.creditcard.booking.domain.CheckoutPaymentAttempt;
import com.creditcard.booking.domain.Room;
import com.creditcard.booking.domain.RoomStatus;
import com.creditcard.booking.exception.BillNotFoundException;
import com.creditcard.booking.exception.BookingNotFoundException;
import com.creditcard.booking.exception.CardRequiredException;
import com.creditcard.booking.exception.CheckoutRejectedException;
import com.creditcard.booking.exception.InvalidBookingStateException;
import com.creditcard.booking.exception.InvalidDateRangeException;
import com.creditcard.booking.exception.RoomNotFoundException;
import com.creditcard.booking.exception.RoomNotBookableException;
import com.creditcard.booking.exception.RoomUnavailableException;
import com.creditcard.booking.grpc.IdempotencyKeyClientInterceptor;
import com.creditcard.booking.kafka.event.TransactionStatusEvent;
import com.creditcard.booking.repository.BookingRepository;
import com.creditcard.booking.repository.BookingRoomNightRepository;
import com.creditcard.booking.repository.ChargeRepository;
import com.creditcard.booking.repository.CheckoutPaymentAttemptRepository;
import com.creditcard.booking.repository.ProcessedEventRepository;
import com.creditcard.booking.repository.RoomRepository;
import com.creditcard.transaction.grpc.v1.InitiateTransactionRequest;
import com.creditcard.transaction.grpc.v1.InitiateTransactionResponse;
import com.creditcard.transaction.grpc.v1.TransactionServiceGrpc;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** A booking is confirmed synchronously, with its full guest record, the instant it's
 *  created — no card, no payment-core call, no intermediate state (2026-10-31 rework;
 *  see specs/011-charges/research.md §2/§8). The checkout saga this layer built for
 *  extras is unaffected and still collects the room's cost too, now that it's part of
 *  the balance due from the moment of confirmation. Hotel layers never touch card data
 *  themselves — this class only forwards it to transaction-service over the existing
 *  gRPC contract and reacts to the result (CLAUDE.md Working approach). */
@Service
public class BookingService {

    private static final Logger log = LoggerFactory.getLogger(BookingService.class);
    private static final String CURRENCY_CODE = "USD";
    private static final String IDEMPOTENCY_PREFIX = "booking:";
    /** Statuses that count as "paid" toward a booking's balance due (data-model.md's
     *  balance formula) — AUTHORIZED the normal way, or LATE_AUTHORIZED after a
     *  sweep (FR-012b). */
    private static final List<CheckoutAttemptStatus> PAID_CHECKOUT_STATUSES =
            List.of(CheckoutAttemptStatus.AUTHORIZED, CheckoutAttemptStatus.LATE_AUTHORIZED);
    /** InitiateTransaction is retried only on these: the call may not have reached transaction-service. */
    private static final Set<Status.Code> RETRYABLE_CODES = EnumSet.of(Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED);
    private static final int MAX_INITIATE_ATTEMPTS = 3;

    /**
     * transaction-service sets this trailer (same two strings) on the UNAVAILABLE it answers when Mastercard Account
     * Validation could not be reached. It means "the card was not checked", not "transaction-service is down", so it
     * is a rejection to report, never a failure to retry.
     */
    static final Metadata.Key<String> REJECT_REASON =
            Metadata.Key.of("x-reject-reason", Metadata.ASCII_STRING_MARSHALLER);
    static final String CARD_VALIDATION_UNAVAILABLE = "CARD_VALIDATION_UNAVAILABLE";

    private final BookingRepository bookingRepository;
    private final RoomRepository roomRepository;
    private final BookingRoomNightRepository bookingRoomNightRepository;
    private final ProcessedEventRepository processedEventRepository;
    private final ChargeRepository chargeRepository;
    private final CheckoutPaymentAttemptRepository checkoutPaymentAttemptRepository;
    private final TransactionServiceGrpc.TransactionServiceBlockingStub transactionServiceBlockingStub;
    private final IdempotencyKeyService idempotencyKeyService;
    private final CheckoutPaymentLedger checkoutPaymentLedger;
    private final String merchantId;
    private final GuestIdentityPolicy guestIdentityPolicy;
    private final BillCalculator billCalculator;
    private final BillStore billStore;

    /**
     * How long one InitiateTransaction call for the checkout charge may take before booking gives up on that try and
     * retries with the same key. Must stay ABOVE transaction-service's {@code card-validation.timeout-seconds}
     * (3 s), or a slow Mastercard check looks like a lost call. Not a constructor argument so the many places that
     * build this class by hand keep working; the default is the same as the property's.
     */
    @Value("${booking.transaction-call-deadline-seconds:5}")
    private long transactionCallDeadlineSeconds = 5;

    public BookingService(BookingRepository bookingRepository,
                           RoomRepository roomRepository,
                           BookingRoomNightRepository bookingRoomNightRepository,
                           ProcessedEventRepository processedEventRepository,
                           ChargeRepository chargeRepository,
                           CheckoutPaymentAttemptRepository checkoutPaymentAttemptRepository,
                           TransactionServiceGrpc.TransactionServiceBlockingStub transactionServiceBlockingStub,
                           IdempotencyKeyService idempotencyKeyService,
                           CheckoutPaymentLedger checkoutPaymentLedger,
                           @Value("${booking.merchant-id}") String merchantId,
                           GuestIdentityPolicy guestIdentityPolicy,
                           BillCalculator billCalculator,
                           BillStore billStore) {
        this.bookingRepository = bookingRepository;
        this.roomRepository = roomRepository;
        this.bookingRoomNightRepository = bookingRoomNightRepository;
        this.processedEventRepository = processedEventRepository;
        this.chargeRepository = chargeRepository;
        this.checkoutPaymentAttemptRepository = checkoutPaymentAttemptRepository;
        this.transactionServiceBlockingStub = transactionServiceBlockingStub;
        this.idempotencyKeyService = idempotencyKeyService;
        this.checkoutPaymentLedger = checkoutPaymentLedger;
        this.merchantId = merchantId;
        this.guestIdentityPolicy = guestIdentityPolicy;
        this.billCalculator = billCalculator;
        this.billStore = billStore;
    }

    /**
     * Confirms a booking, honoring an optional Idempotency-Key. A null key behaves exactly
     * like {@link #createConfirmedBooking(BookingRequest)}. With a key, a replay returns the
     * first request's stored booking without creating another one or re-checking the room.
     */
    @Transactional
    public Booking createConfirmedBooking(String idempotencyKey, BookingRequest request) {
        if (idempotencyKey == null) {
            return createConfirmedBooking(request);
        }
        Optional<IdempotencyKeyService.StoredResult> replay = idempotencyKeyService.claimOrReplay(idempotencyKey);
        if (replay.isPresent()) {
            return getById(replay.get().resourceId());
        }
        Booking booking = createConfirmedBooking(request);
        idempotencyKeyService.recordResult(idempotencyKey, booking.getId(), booking.getStatus().name());
        return booking;
    }

    /**
     * One transaction: insert the CONFIRMED booking row (with its full guest record and
     * its rate-locked room cost, research.md §2) and its booking_room_nights rows
     * (research.md §1). A unique-constraint violation on the latter means the room is
     * already taken for an overlapping night — translated to a 409 (FR-007). The only
     * other rejection is a missing required field or an invalid date range, both
     * rejected before any row is written (FR-019/FR-020) — there is no intermediate
     * state to roll back from any more.
     */
    @Transactional
    public Booking createConfirmedBooking(BookingRequest request) {
        return createConfirmedBookingWithSource(request, BookingSource.STAFF);
    }

    /** As {@link #createConfirmedBooking(BookingRequest)}, recording who made the booking
     *  (STAFF, or ONLINE from the public front office). The price and checks are the same. */
    @Transactional
    public Booking createConfirmedBookingWithSource(BookingRequest request, BookingSource source) {
        return createConfirmedBookingWithSource(request, source, null);
    }

    /** As above, also recording the guest's card check (verdict, referenceId, last 4 digits only).
     *  {@code cardValidation} is null for staff bookings, which have no card at this step. */
    @Transactional
    public Booking createConfirmedBookingWithSource(BookingRequest request, BookingSource source,
                                                    CardValidationResult cardValidation) {
        if (!request.checkOut().isAfter(request.checkIn())) {
            throw new InvalidDateRangeException(request.checkIn(), request.checkOut());
        }
        guestIdentityPolicy.validate(request.dateOfBirth(), LocalDate.now());
        Room room = roomRepository.findById(request.roomId())
                .orElseThrow(() -> new RoomNotFoundException(request.roomId()));
        String notBookable = RoomBookingRules.reasonNotBookable(room, request.checkIn(), LocalDate.now());
        if (notBookable != null) {
            throw new RoomNotBookableException(notBookable);
        }

        long nights = ChronoUnit.DAYS.between(request.checkIn(), request.checkOut());
        BigDecimal roomChargeAmount = room.getNightlyRate().multiply(BigDecimal.valueOf(nights));

        Booking booking = new Booking();
        booking.setRoomId(room.getId());
        booking.setFirstName(request.firstName().trim());
        booking.setLastName(request.lastName().trim());
        booking.setGovIdLast4(request.govIdLast4());
        booking.setDateOfBirth(request.dateOfBirth());
        booking.setGuestPhone(request.guestPhone());
        booking.setGuestEmail(request.guestEmail());
        booking.setVisitingFrom(request.visitingFrom());
        booking.setAdults(request.adults() != null ? request.adults() : 1);
        booking.setChildren(request.children() != null ? request.children() : 0);
        booking.setCheckIn(request.checkIn());
        booking.setCheckOut(request.checkOut());
        booking.setExpectedArrivalTime(request.expectedArrivalTime());
        booking.setExpectedDepartureTime(request.expectedDepartureTime());
        booking.setNotes(request.notes());
        booking.setStatus(BookingStatus.CONFIRMED);
        booking.setSource(source);
        if (cardValidation != null) {
            booking.setCardValidationStatus(cardValidation.status());
            booking.setCardValidationReferenceId(cardValidation.referenceId());
            booking.setCardLast4(cardValidation.last4());
        }
        booking.setRoomChargeAmount(roomChargeAmount);
        Booking savedBooking = bookingRepository.save(booking);

        List<BookingRoomNight> bookingNights = request.checkIn().datesUntil(request.checkOut())
                .map(date -> new BookingRoomNight(savedBooking.getId(), room.getId(), date))
                .toList();
        try {
            bookingRoomNightRepository.saveAll(bookingNights);
            bookingRoomNightRepository.flush();
        } catch (DataIntegrityViolationException e) {
            throw new RoomUnavailableException(room.getId(), request.checkIn(), request.checkOut());
        }
        return savedBooking;
    }

    public Booking getById(UUID id) {
        return bookingRepository.findById(id).orElseThrow(() -> new BookingNotFoundException(id));
    }

    /** FR-001/FR-002: staff add a charge to a booking only while it's CHECKED_IN. */
    @Transactional
    public Charge addCharge(UUID bookingId, ChargeRequest request) {
        Booking booking = getById(bookingId);
        if (booking.getStatus() != BookingStatus.CHECKED_IN) {
            throw new InvalidBookingStateException(bookingId,
                    "booking must be CHECKED_IN to add a charge (current: " + booking.getStatus() + ")");
        }
        Charge charge = new Charge();
        charge.setBookingId(bookingId);
        charge.setType(request.type());
        charge.setDescription(request.description());
        charge.setAmount(request.amount());
        return chargeRepository.save(charge);
    }

    /** FR-003: line items, oldest first. */
    public List<Charge> getCharges(UUID bookingId) {
        return chargeRepository.findByBookingIdOrderByCreatedAtAsc(bookingId);
    }

    /**
     * What is still to be paid: the bill's grand total (room, service fee, extras and taxes, all worked
     * out by {@link BillCalculator}) less what a legacy booking already paid for its room at booking time
     * (FR-021) and what was already paid at checkout. The room cost is the rate-locked
     * {@code roomChargeAmount} set once at booking creation, never recomputed from the room's current rate
     * (research.md §2). A stay checked out under an older version has no stored bill and nothing to pay.
     */
    public BigDecimal getBalanceDue(Booking booking) {
        Optional<Bill> bill = billFor(booking);
        if (bill.isEmpty()) {
            return BigDecimal.ZERO;
        }
        return balanceDue(booking, bill.get());
    }

    private BigDecimal balanceDue(Booking booking, Bill bill) {
        BigDecimal legacyPaidAmount = booking.getLegacyRoomPaymentTransactionId() != null
                ? booking.getRoomChargeAmount()
                : BigDecimal.ZERO;
        BigDecimal paidAtCheckout = checkoutPaymentAttemptRepository
                .findByBookingIdInAndStatusIn(List.of(booking.getId()), PAID_CHECKOUT_STATUSES).stream()
                .map(CheckoutPaymentAttempt::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return bill.grandTotal().subtract(legacyPaidAmount).subtract(paidAtCheckout);
    }

    /** The bill as it stands: the stored one once the stay is checked out (empty if it was checked out before
     *  bills were stored), otherwise worked out now from the room charge and the extras so far. */
    private Optional<Bill> billFor(Booking booking) {
        if (booking.getStatus() == BookingStatus.CHECKED_OUT) {
            return billStore.findPaidBill(booking.getId());
        }
        return Optional.of(currentBill(booking));
    }

    private Bill currentBill(Booking booking) {
        return billCalculator.calculate(booking.getRoomChargeAmount(),
                chargeRepository.findByBookingIdOrderByCreatedAtAsc(booking.getId()));
    }

    /** The itemized bill shown on the checkout payment screen, with the balance still due. */
    public BillResponse getBill(UUID bookingId) {
        Booking booking = getById(bookingId);
        Bill bill = billFor(booking).orElseThrow(() -> new BillNotFoundException(bookingId));
        List<BillResponse.Line> lines = bill.lines().stream()
                .map(l -> new BillResponse.Line(l.costCode(), l.description(), l.amount(), l.tax()))
                .toList();
        return new BillResponse(bookingId, CURRENCY_CODE, lines, bill.subtotal(), bill.totalTax(),
                bill.grandTotal(), balanceDue(booking, bill));
    }

    /**
     * FR-005/FR-006 (layer 2b): checks a CONFIRMED booking in, transitioning its room
     * VACANT_CLEAN -> OCCUPIED and the booking CONFIRMED -> CHECKED_IN. The room is
     * updated before the booking, both via the conditional-update pattern
     * (research.md §2) — a fixed lock order, shared with checkOut, rules out a
     * cross-operation deadlock (plan.md Key Design Decision #3). Either conditional
     * update affecting zero rows aborts the whole operation (transaction rolls back).
     */
    @Transactional
    public Booking checkIn(UUID bookingId) {
        Booking booking = getById(bookingId);
        if (booking.getStatus() != BookingStatus.CONFIRMED) {
            throw new InvalidBookingStateException(bookingId,
                    "booking must be CONFIRMED to check in (current: " + booking.getStatus() + ")");
        }

        int roomUpdated = roomRepository.updateStatusIfCurrent(
                booking.getRoomId(), RoomStatus.OCCUPIED, RoomStatus.VACANT_CLEAN);
        if (roomUpdated == 0) {
            throw new InvalidBookingStateException(bookingId, "room is not VACANT_CLEAN");
        }

        int bookingUpdated = bookingRepository.updateStatusIfCurrent(
                bookingId, BookingStatus.CHECKED_IN, BookingStatus.CONFIRMED);
        if (bookingUpdated == 0) {
            throw new InvalidBookingStateException(bookingId, "booking is no longer CONFIRMED");
        }

        return getById(bookingId);
    }

    /**
     * FR-007/FR-008/FR-009 (layer 2b, extended by layer 2c): checks a CHECKED_IN booking out.
     * Zero balance (FR-013) completes at once, with no card and no payment call. A balance above
     * zero (FR-007) needs a card. The PENDING attempt is committed before any payment call
     * ({@link CheckoutPaymentLedger#begin}), so a crash during the call cannot lose it. The call
     * carries the attempt id as its Idempotency-Key and is retried with that same key, so a call
     * that was processed but whose reply was lost still creates one transaction. No database
     * transaction is open while the payment call is in flight. An attempt that never gets a reply
     * stays PENDING, and the sweep resolves it by key.
     */
    public Booking checkOut(UUID bookingId, CardDetails card) {
        Booking booking = getById(bookingId);
        if (booking.getStatus() != BookingStatus.CHECKED_IN) {
            throw new InvalidBookingStateException(bookingId,
                    "booking must be CHECKED_IN to check out (current: " + booking.getStatus() + ")");
        }

        // The grand total (tax included) is what is charged; the same bill is stored with the attempt.
        Bill bill = currentBill(booking);
        BigDecimal balanceDue = balanceDue(booking, bill);
        if (balanceDue.compareTo(BigDecimal.ZERO) <= 0) {
            checkoutPaymentLedger.completeWithNoBalance(booking, bill);
            return getById(bookingId);
        }
        if (card == null) {
            throw new CardRequiredException(bookingId, balanceDue);
        }

        CheckoutPaymentAttempt attempt = checkoutPaymentLedger.begin(bookingId, balanceDue, bill);
        Optional<String> transactionId = initiateWithRetry(attempt, card);
        if (transactionId.isPresent()) {
            checkoutPaymentLedger.linkTransaction(attempt.getId(), transactionId.get());
            checkoutPaymentLedger.applyParked(transactionId.get());
        }
        return getById(bookingId);
    }

    /**
     * Calls InitiateTransaction with the attempt id as its Idempotency-Key. Only failures where the
     * call may not have reached transaction-service are retried, and the same key makes that retry
     * safe. Returns the transactionId, or empty when no reply arrived. The attempt then stays PENDING.
     *
     * <p>A rejection (bad card details, Mastercard did not match the card, Mastercard could not be asked) means
     * transaction-service refused before it created or took anything. It is never retried. It surfaces as a
     * {@link CheckoutRejectedException} carrying transaction-service's message, and see {@link #rejected}.
     */
    private Optional<String> initiateWithRetry(CheckoutPaymentAttempt attempt, CardDetails card) {
        InitiateTransactionRequest grpcRequest = InitiateTransactionRequest.newBuilder()
                .setCardNumber(card.cardNumber())
                .setCardExpiry(card.expiry())
                .setCvv(card.cvv())
                .setCardholderName(card.cardholderName())
                .setAmount(attempt.getAmount().toPlainString())
                .setCurrencyCode(CURRENCY_CODE)
                .setMerchantId(merchantId)
                .build();
        String key = attempt.getId().toString();
        for (int i = 1; i <= MAX_INITIATE_ATTEMPTS; i++) {
            try {
                InitiateTransactionResponse response = IdempotencyKeyClientInterceptor.withKey(key,
                        () -> transactionServiceBlockingStub.withWaitForReady()
                                .withDeadlineAfter(transactionCallDeadlineSeconds, TimeUnit.SECONDS)
                                .initiateTransaction(grpcRequest));
                return Optional.of(response.getTransactionId());
            } catch (StatusRuntimeException e) {
                Optional<CheckoutRejectedException.Kind> rejection = rejectionKind(e);
                if (rejection.isPresent()) {
                    throw rejected(attempt, rejection.get(), e, i);
                }
                if (!RETRYABLE_CODES.contains(e.getStatus().getCode())) {
                    log.warn("InitiateTransaction for checkout attempt {} failed with {}; not retrying — the attempt "
                            + "stays PENDING until the sweep resolves it by key", key, e.getStatus().getCode());
                    return Optional.empty();
                }
                log.warn("InitiateTransaction attempt {}/{} for checkout attempt {} failed with {}; retrying with the "
                        + "same key", i, MAX_INITIATE_ATTEMPTS, key, e.getStatus().getCode());
            }
        }
        log.warn("InitiateTransaction for checkout attempt {} got no reply after {} attempts; the attempt stays "
                + "PENDING until the sweep resolves it by key", key, MAX_INITIATE_ATTEMPTS);
        return Optional.empty();
    }

    /** Which kind of rejection this is, or empty when it is any other failure (including a plain UNAVAILABLE). */
    private static Optional<CheckoutRejectedException.Kind> rejectionKind(StatusRuntimeException e) {
        return switch (e.getStatus().getCode()) {
            case INVALID_ARGUMENT -> Optional.of(CheckoutRejectedException.Kind.CARD_INVALID);
            case FAILED_PRECONDITION -> Optional.of(CheckoutRejectedException.Kind.CARD_NOT_VERIFIED);
            case UNAVAILABLE -> {
                Metadata trailers = Status.trailersFromThrowable(e);
                boolean cardCheckDown = trailers != null && CARD_VALIDATION_UNAVAILABLE.equals(trailers.get(REJECT_REASON));
                yield cardCheckDown ? Optional.of(CheckoutRejectedException.Kind.CARD_CHECK_UNAVAILABLE) : Optional.empty();
            }
            default -> Optional.empty();
        };
    }

    /**
     * transaction-service's card-check messages name the request fields ("card_number must be 13-19 digits"). Staff
     * read them on screen, so the field names become plain words and the first letter a capital. The wording stays
     * transaction-service's; nothing is added about the card.
     */
    static String readable(String description) {
        String text = description
                .replace("card_number", "card number")
                .replace("card_expiry", "card expiry")
                .replace("cardholder_name", "cardholder name")
                .replace("cvv", "CVV");
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /**
     * transaction-service rejected the charge. On the FIRST call nothing else can be in flight for this attempt, and
     * transaction-service refuses before it creates anything, so the attempt is marked FAILED right away and the
     * booking goes back to CHECKED_IN: staff see the reason and can try another card (a new attempt, a new key).
     *
     * <p>On a LATER call (an earlier one timed out or lost its reply) that is not safe to conclude: the earlier call
     * may still be finishing and may yet create the transaction. Marking the attempt FAILED could then leave a charge
     * with no checkout, so the attempt stays PENDING and the sweep settles it by key. Staff still get the reason.
     */
    private CheckoutRejectedException rejected(CheckoutPaymentAttempt attempt, CheckoutRejectedException.Kind kind,
                                               StatusRuntimeException e, int callNumber) {
        String description = e.getStatus().getDescription();
        String message;
        if (description == null || description.isBlank()) {
            message = switch (kind) {
                case CARD_INVALID -> "The card details are not valid.";
                case CARD_NOT_VERIFIED -> "The card could not be verified. Check the card details or use another card.";
                case CARD_CHECK_UNAVAILABLE -> "The card could not be checked right now. Please try again in a moment.";
            };
        } else {
            message = kind == CheckoutRejectedException.Kind.CARD_INVALID ? readable(description) : description;
        }
        if (callNumber == 1) {
            checkoutPaymentLedger.applyOutcome(attempt, CheckoutPaymentLedger.OUTCOME_FAILED);
            log.warn("Checkout attempt {} rejected ({}): attempt marked FAILED, booking back to CHECKED_IN",
                    attempt.getId(), kind);
        } else {
            log.warn("Checkout attempt {} rejected ({}) on call {}, after an earlier call got no reply: the attempt stays "
                    + "PENDING because that earlier call may still create a transaction; the sweep resolves it by key",
                    attempt.getId(), kind, callNumber);
        }
        return new CheckoutRejectedException(kind, message);
    }

    /**
     * FR-012a (Clarifications): the sweep calls this once per stuck attempt that transaction-service
     * says was never charged. The attempt is expired and the booking goes back to CHECKED_IN.
     */
    @Transactional
    public void expireCheckoutAttempt(CheckoutPaymentAttempt attempt) {
        int attemptUpdated = checkoutPaymentAttemptRepository.updateStatusIfCurrent(
                attempt.getId(), CheckoutAttemptStatus.EXPIRED, CheckoutAttemptStatus.PENDING);
        if (attemptUpdated == 1) {
            bookingRepository.updateStatusIfCurrent(
                    attempt.getBookingId(), BookingStatus.CHECKED_IN, BookingStatus.CHECKOUT_PENDING);
        }
    }

    /**
     * Consumes transaction.status.updated (via TransactionStatusConsumer). Finds the attempt by
     * transactionId. If no attempt is linked yet, the outcome is parked durably and the consumer acks.
     * It is applied once the attempt links, or when the sweep resolves it, so no delivery is dropped.
     */
    @Transactional
    public void handlePaymentOutcome(TransactionStatusEvent event) {
        TransactionStatusEvent.Payload payload = event.getPayload();
        Optional<CheckoutPaymentAttempt> attempt =
                checkoutPaymentAttemptRepository.findByTransactionId(payload.getTransactionId());
        if (attempt.isEmpty()) {
            checkoutPaymentLedger.park(payload.getTransactionId(), event.getEventId(), payload.getOutcome());
            return;
        }
        if (markProcessedOrSkip(event)) {
            checkoutPaymentLedger.applyOutcome(attempt.get(), payload.getOutcome());
        }
    }

    private boolean markProcessedOrSkip(TransactionStatusEvent event) {
        String idempotencyKey = IDEMPOTENCY_PREFIX + event.getEventType() + ":" + event.getEventId();
        int inserted = processedEventRepository.insertIfAbsent(idempotencyKey);
        if (inserted == 0) {
            log.debug("Duplicate transaction.status.updated event, skipping: {}", idempotencyKey);
            return false;
        }
        return true;
    }
}
