package com.creditcard.booking.controller;

import com.creditcard.booking.controller.dto.BillResponse;
import com.creditcard.booking.controller.dto.BookingDetailResponse;
import com.creditcard.booking.controller.dto.BookingRequest;
import com.creditcard.booking.controller.dto.CardDetails;
import com.creditcard.booking.controller.dto.ChargeRequest;
import com.creditcard.booking.controller.dto.ChargeResponse;
import com.creditcard.booking.controller.dto.CheckOutRequest;
import com.creditcard.booking.domain.Booking;
import com.creditcard.booking.domain.Charge;
import com.creditcard.booking.exception.InvalidIdempotencyKeyException;
import com.creditcard.booking.service.BookingService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/bookings")
public class BookingController {

    /** Optional. Same key + same creation = the first request's stored booking, never a duplicate. */
    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    /** Matches the idempotency_keys.idempotency_key column width. */
    static final int MAX_IDEMPOTENCY_KEY_LENGTH = 255;
    /** Set by the gateway from the verified JWT (it overwrites any client-sent value). */
    static final String ROLE_HEADER = "X-User-Role";

    private final BookingService bookingService;

    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    /** FR-020: the booking is confirmed synchronously — this response already reflects
     *  the confirmed booking, with no payment-core call made and no intermediate state
     *  to poll for. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BookingDetailResponse create(
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @RequestHeader(value = ROLE_HEADER, required = false) String role,
            @Valid @RequestBody BookingRequest request) {
        Booking booking = bookingService.createConfirmedBooking(normalize(idempotencyKey), request);
        return toDetailResponse(booking, role);
    }

    /** A blank header counts as absent, so it behaves exactly like no header at all. */
    private static String normalize(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        if (idempotencyKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new InvalidIdempotencyKeyException(MAX_IDEMPOTENCY_KEY_LENGTH);
        }
        return idempotencyKey;
    }

    @GetMapping("/{id}")
    public BookingDetailResponse get(@PathVariable UUID id,
                                     @RequestHeader(value = ROLE_HEADER, required = false) String role) {
        return toDetailResponse(bookingService.getById(id), role);
    }

    /** FR-005/FR-006 (layer 2b), front-desk only (enforced at the gateway). */
    @PostMapping("/{id}/check-in")
    public BookingDetailResponse checkIn(@PathVariable UUID id,
                                         @RequestHeader(value = ROLE_HEADER, required = false) String role) {
        return toDetailResponse(bookingService.checkIn(id), role);
    }

    /**
     * FR-007/FR-008/FR-009 (layer 2b, extended by layer 2c). {@code request} is
     * entirely optional — no body, or {@code {}}, is valid for a zero-balance
     * checkout (contracts/api.md); whether a card is actually required is a
     * business-logic decision made in BookingService, not bean validation here.
     */
    @PostMapping("/{id}/check-out")
    public BookingDetailResponse checkOut(@PathVariable UUID id,
                                           @RequestHeader(value = ROLE_HEADER, required = false) String role,
                                           @Valid @RequestBody(required = false) CheckOutRequest request) {
        CardDetails card = request != null ? request.card() : null;
        return toDetailResponse(bookingService.checkOut(id, card), role);
    }

    /** The itemized checkout bill: cost-coded lines, subtotal, taxes and grand total, all worked out here.
     *  Front desk and admin (the broad bookings rule in the gateway). */
    @GetMapping("/{id}/bill")
    public BillResponse bill(@PathVariable UUID id) {
        return bookingService.getBill(id);
    }

    /** FR-001/FR-002 (layer 2c), front-desk only (enforced at the gateway). */
    @PostMapping("/{id}/charges")
    @ResponseStatus(HttpStatus.CREATED)
    public ChargeResponse addCharge(@PathVariable UUID id, @Valid @RequestBody ChargeRequest request) {
        return toChargeResponse(bookingService.addCharge(id, request));
    }

    /** FR-003 (layer 2c), front-desk or housekeeping (enforced at the gateway). */
    @GetMapping("/{id}/charges")
    public List<ChargeResponse> getCharges(@PathVariable UUID id) {
        return bookingService.getCharges(id).stream().map(this::toChargeResponse).toList();
    }

    /** Roles that may see a guest's ID last 4 and date of birth. Anything else -- housekeeping, no role
     *  header, an unknown role -- does not (fail closed). */
    private static boolean canSeeIdentity(String role) {
        return "FRONT_DESK".equals(role) || "ADMIN".equals(role);
    }

    private BookingDetailResponse toDetailResponse(Booking booking, String role) {
        boolean identity = canSeeIdentity(role);
        List<ChargeResponse> charges = bookingService.getCharges(booking.getId()).stream()
                .map(this::toChargeResponse)
                .toList();
        return new BookingDetailResponse(
                booking.getId(),
                booking.getRoomId(),
                booking.getStatus(),
                booking.getCancellationReason(),
                booking.getFirstName(),
                booking.getLastName(),
                identity ? booking.getGovIdLast4() : null,
                identity ? booking.getDateOfBirth() : null,
                booking.getGuestPhone(),
                booking.getGuestEmail(),
                booking.getVisitingFrom(),
                booking.getAdults(),
                booking.getChildren(),
                booking.getCheckIn(),
                booking.getCheckOut(),
                booking.getExpectedArrivalTime(),
                booking.getExpectedDepartureTime(),
                booking.getNotes(),
                charges,
                bookingService.getBalanceDue(booking));
    }

    private ChargeResponse toChargeResponse(Charge charge) {
        return new ChargeResponse(charge.getId(), charge.getType(), charge.getDescription(),
                charge.getAmount(), charge.getCreatedAt());
    }
}
