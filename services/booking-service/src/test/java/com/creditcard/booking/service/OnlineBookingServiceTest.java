package com.creditcard.booking.service;

import com.creditcard.booking.controller.dto.CardDetails;
import com.creditcard.booking.controller.dto.PublicEstimateResponse;
import com.creditcard.booking.kafka.event.BookingConfirmedEvent;
import org.mockito.ArgumentCaptor;
import com.creditcard.booking.controller.dto.PublicBookingRequest;
import com.creditcard.booking.exception.CardNotVerifiedException;
import com.creditcard.booking.exception.CardValidationUnavailableException;
import com.creditcard.booking.controller.dto.BookingRequest;
import com.creditcard.booking.controller.dto.PublicAvailabilityResponse;
import com.creditcard.booking.controller.dto.PublicBookingResponse;
import com.creditcard.booking.domain.Booking;
import com.creditcard.booking.domain.BookingSource;
import com.creditcard.booking.domain.BookingStatus;
import com.creditcard.booking.domain.Room;
import com.creditcard.booking.exception.BookingWindowException;
import com.creditcard.booking.exception.RoomNotFoundException;
import com.creditcard.booking.repository.RoomRepository;
import org.junit.jupiter.api.BeforeEach;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OnlineBookingServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 19);

    @Mock
    private RoomAvailabilityService roomAvailabilityService;
    @Mock
    private BookingService bookingService;
    @Mock
    private RoomRepository roomRepository;
    @Mock
    private CardValidationService cardValidationService;
    @Mock
    private com.creditcard.booking.kafka.BookingEventPublisher eventPublisher;

    private OnlineBookingService service;

    @BeforeEach
    void setUp() {
        service = new OnlineBookingService(roomAvailabilityService, bookingService, roomRepository,
                new OnlineBookingPolicy(14, 365), new GuestIdentityPolicy(18), cardValidationService,
                new BillCalculator(new BillingProperties()), eventPublisher);
        // Any room the tests do not stub sleeps 2, which is what request() asks for.
        lenient().when(roomRepository.findById(any()))
                .thenReturn(Optional.of(room(UUID.randomUUID(), "199", "STANDARD", "100.00", List.of())));
    }

    private static Room detailedRoom(String number, String type, String view, String rate, int maxGuests, List<String> amenities) {
        Room room = room(UUID.randomUUID(), number, type, rate, List.of("Wi-Fi"));
        room.setRoomView(view);
        room.setMaxGuests(maxGuests);
        room.setAmenities(new java.util.LinkedHashSet<>(amenities));
        room.setPhotos(List.of(new com.creditcard.booking.domain.RoomPhoto("/rooms/a.svg", "alt a")));
        return room;
    }

    @Test
    void search_filtersByTypeViewGuestsAndPrice_andReportsFacetsOfEverythingFree() {
        Room cheapGarden = detailedRoom("101", "STANDARD", "GARDEN", "119.00", 2, List.of("DESK", "WIFI"));
        Room cityFamily = detailedRoom("204", "DELUXE", "CITY", "199.00", 4, List.of("WIFI"));
        Room sunnySuite = detailedRoom("306", "SUITE", "SUNNY", "349.00", 5, List.of("WIFI"));
        when(roomAvailabilityService.findAvailable(TODAY.plusDays(1), TODAY.plusDays(2)))
                .thenReturn(List.of(cheapGarden, cityFamily, sunnySuite));
        var day1 = TODAY.plusDays(1);
        var day2 = TODAY.plusDays(2);

        assertThat(service.search(day1, day2, TODAY, new RoomSearchFilter("deluxe", null, null, null)).rooms())
                .extracting(r -> r.roomNumber()).containsExactly("204");
        assertThat(service.search(day1, day2, TODAY, new RoomSearchFilter(null, "SUNNY", null, null)).rooms())
                .extracting(r -> r.roomNumber()).containsExactly("306");
        assertThat(service.search(day1, day2, TODAY, new RoomSearchFilter(null, null, 3, null)).rooms())
                .extracting(r -> r.roomNumber()).containsExactly("204", "306");
        var priced = service.search(day1, day2, TODAY, new RoomSearchFilter(null, null, null, new BigDecimal("199.00")));
        assertThat(priced.rooms()).extracting(r -> r.roomNumber()).containsExactly("101", "204");

        // facets and totalAvailable ignore the filters, so the controls do not shrink as the guest narrows
        assertThat(priced.totalAvailable()).isEqualTo(3);
        assertThat(priced.facets().roomTypes()).containsExactly("DELUXE", "STANDARD", "SUITE");
        assertThat(priced.facets().views()).containsExactly("CITY", "GARDEN", "SUNNY");
        assertThat(priced.facets().maxGuests()).isEqualTo(5);
        assertThat(priced.facets().minNightlyRate()).isEqualByComparingTo("119.00");
        assertThat(priced.facets().maxNightlyRate()).isEqualByComparingTo("349.00");
    }

    @Test
    void search_offerCarriesRoomDetails_withAmenitiesInDisplayOrder() {
        Room room = detailedRoom("101", "STANDARD", "GARDEN", "119.00", 2, List.of("DESK", "WIFI", "MINIBAR"));
        room.setDescription("Calm room.");
        room.setBedType("Queen bed");
        room.setSizeSqm(24);
        room.setFloor(1);
        room.setBathroom("PRIVATE_SHOWER");
        room.setIncluded(List.of("Wi-Fi", "Breakfast"));
        when(roomAvailabilityService.findAvailable(TODAY.plusDays(1), TODAY.plusDays(3))).thenReturn(List.of(room));

        var offer = service.search(TODAY.plusDays(1), TODAY.plusDays(3), TODAY).rooms().get(0);

        assertThat(offer.amenities()).containsExactly("WIFI", "MINIBAR", "DESK");
        assertThat(offer.breakfastIncluded()).isTrue();
        assertThat(offer.description()).isEqualTo("Calm room.");
        assertThat(offer.bedType()).isEqualTo("Queen bed");
        assertThat(offer.sizeSqm()).isEqualTo(24);
        assertThat(offer.floor()).isEqualTo(1);
        assertThat(offer.view()).isEqualTo("GARDEN");
        assertThat(offer.bathroom()).isEqualTo("PRIVATE_SHOWER");
        assertThat(offer.photos()).extracting(p -> p.url()).containsExactly("/rooms/a.svg");
    }

    @Test
    void search_noRoomsFree_hasEmptyFacets() {
        when(roomAvailabilityService.findAvailable(TODAY.plusDays(1), TODAY.plusDays(2))).thenReturn(List.of());

        var response = service.search(TODAY.plusDays(1), TODAY.plusDays(2), TODAY);

        assertThat(response.totalAvailable()).isZero();
        assertThat(response.facets().maxGuests()).isZero();
        assertThat(response.facets().roomTypes()).isEmpty();
    }

    @Test
    void search_guestsBelowOne_isRejected() {
        assertThatThrownBy(() -> service.search(TODAY.plusDays(1), TODAY.plusDays(2), TODAY,
                new RoomSearchFilter(null, null, 0, null))).isInstanceOf(BookingWindowException.class);
    }

    @Test
    void book_moreGuestsThanTheRoomSleeps_isRejectedBeforeTheCardIsChecked() {
        UUID roomId = UUID.randomUUID();
        Room small = room(roomId, "101", "STANDARD", "119.00", List.of());
        small.setMaxGuests(2);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(small));
        PublicBookingRequest three = new PublicBookingRequest(roomId, TODAY.plusDays(1), TODAY.plusDays(2), "Jane", "Doe", "1234", java.time.LocalDate.of(1990, 5, 17), 
                "+1-555-0100", null, null, 2, 1, null, null, null, CARD);

        assertThatThrownBy(() -> service.book(three, TODAY)).isInstanceOf(BookingWindowException.class)
                .hasMessageContaining("sleeps at most 2 guests (requested 3)");

        verify(cardValidationService, never()).validate(any());
    }

    private static Room room(UUID id, String number, String type, String rate, List<String> included) {
        Room room = new Room();
        ReflectionTestUtils.setField(room, "id", id);
        room.setRoomNumber(number);
        room.setRoomType(type);
        room.setNightlyRate(new BigDecimal(rate));
        room.setFloor(1);
        room.setIncluded(included);
        return room;
    }

    private static final CardDetails CARD = new CardDetails("5102589999999913", "10/50", "6173", "Jane Doe");
    private static final CardValidationResult MATCHED = new CardValidationResult("MATCHED", "AVM_abc", "9913");

    private static PublicBookingRequest request(UUID roomId, LocalDate checkIn, LocalDate checkOut) {
        return new PublicBookingRequest(roomId, checkIn, checkOut, "Jane", "Doe", "1234", java.time.LocalDate.of(1990, 5, 17), "+1-555-0100",
                "jane@example.com", null, 2, 0, null, null, null, CARD);
    }

    @Test
    void search_pricesEachRoomServerSide_andListsWhatIsIncluded() {
        UUID roomId = UUID.randomUUID();
        when(roomAvailabilityService.findAvailable(TODAY.plusDays(1), TODAY.plusDays(4)))
                .thenReturn(List.of(room(roomId, "201", "DELUXE", "179.00", List.of("Wi-Fi", "Breakfast"))));

        PublicAvailabilityResponse response = service.search(TODAY.plusDays(1), TODAY.plusDays(4), TODAY);

        assertThat(response.nights()).isEqualTo(3);
        assertThat(response.rooms()).hasSize(1);
        var offer = response.rooms().get(0);
        assertThat(offer.roomId()).isEqualTo(roomId);
        assertThat(offer.roomNumber()).isEqualTo("201");
        assertThat(offer.nightlyRate()).isEqualByComparingTo("179.00");
        assertThat(offer.total()).isEqualByComparingTo("537.00"); // 3 x 179.00
        assertThat(offer.included()).containsExactly("Wi-Fi", "Breakfast");
    }

    @Test
    void search_noRoomsFree_returnsEmptyList() {
        when(roomAvailabilityService.findAvailable(TODAY, TODAY.plusDays(1))).thenReturn(List.of());

        assertThat(service.search(TODAY, TODAY.plusDays(1), TODAY).rooms()).isEmpty();
    }

    @Test
    void search_outsideOnlineRules_rejectedBeforeAnyAvailabilityQuery() {
        assertThatThrownBy(() -> service.search(TODAY, TODAY.plusDays(20), TODAY))
                .isInstanceOf(BookingWindowException.class);

        verify(roomAvailabilityService, never()).findAvailable(any(), any());
    }

    @Test
    void book_createsAnOnlineBooking_andReturnsTheServerPrice() {
        UUID roomId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        PublicBookingRequest request = request(roomId, TODAY.plusDays(2), TODAY.plusDays(4));
        when(cardValidationService.validate(CARD)).thenReturn(MATCHED);
        Booking booking = new Booking();
        ReflectionTestUtils.setField(booking, "id", bookingId);
        booking.setRoomId(roomId);
        booking.setStatus(BookingStatus.CONFIRMED);
        booking.setCheckIn(TODAY.plusDays(2));
        booking.setCheckOut(TODAY.plusDays(4));
        booking.setRoomChargeAmount(new BigDecimal("258.00"));
        when(bookingService.createConfirmedBookingWithSource(request.toBookingRequest(), BookingSource.ONLINE, MATCHED))
                .thenReturn(booking);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room(roomId, "102", "STANDARD", "129.00", List.of("Wi-Fi"))));

        PublicBookingResponse response = service.book(request, TODAY);

        assertThat(response.bookingId()).isEqualTo(bookingId);
        assertThat(response.status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(response.roomNumber()).isEqualTo("102");
        assertThat(response.roomType()).isEqualTo("STANDARD");
        assertThat(response.nights()).isEqualTo(2);
        assertThat(response.total()).isEqualByComparingTo("258.00");
        assertThat(response.payAtCheckout()).isTrue();
    }

    /** Room 106 at 139.00 for 3 nights, as the guest pages show it. */
    @Test
    void estimate_room106ThreeNights_itemizesRoomServiceFeeAndBothTaxes() {
        UUID roomId = UUID.randomUUID();
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room(roomId, "106", "STANDARD", "139.00", List.of())));

        PublicEstimateResponse response = service.estimate(roomId, TODAY.plusDays(10), TODAY.plusDays(13), TODAY);

        assertThat(response.roomNumber()).isEqualTo("106");
        assertThat(response.nights()).isEqualTo(3);
        var estimate = response.estimate();
        assertThat(estimate.currency()).isEqualTo("USD");
        assertThat(estimate.lines()).extracting(l -> l.costCode(), l -> l.amount())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ROOM", new BigDecimal("417.00")),
                        org.assertj.core.groups.Tuple.tuple("SVC", new BigDecimal("8.34")),
                        org.assertj.core.groups.Tuple.tuple("TAX_SALES", new BigDecimal("25.52")),   // 6% of 425.34 = 25.5204
                        org.assertj.core.groups.Tuple.tuple("TAX_OCC", new BigDecimal("25.02")));    // 6% of 417.00
        assertThat(estimate.lines()).extracting(l -> l.tax()).containsExactly(false, false, true, true);
        assertThat(estimate.subtotal()).isEqualTo(new BigDecimal("425.34"));
        assertThat(estimate.totalTax()).isEqualTo(new BigDecimal("50.54"));
        assertThat(estimate.estimatedTotal()).isEqualTo(new BigDecimal("475.88"));
    }

    @Test
    void estimate_unknownRoom_isNotFound() {
        UUID roomId = UUID.randomUUID();
        when(roomRepository.findById(roomId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.estimate(roomId, TODAY.plusDays(1), TODAY.plusDays(2), TODAY))
                .isInstanceOf(RoomNotFoundException.class);
    }

    @Test
    void estimate_datesOutsideTheOnlineRules_areRejected() {
        assertThatThrownBy(() -> service.estimate(UUID.randomUUID(), TODAY.minusDays(1), TODAY.plusDays(1), TODAY))
                .isInstanceOf(BookingWindowException.class);
        assertThatThrownBy(() -> service.estimate(UUID.randomUUID(), TODAY.plusDays(1), TODAY.plusDays(30), TODAY))
                .isInstanceOf(BookingWindowException.class);
    }

    private Booking confirmedBooking(UUID roomId, String email) {
        Booking booking = new Booking();
        ReflectionTestUtils.setField(booking, "id", UUID.randomUUID());
        booking.setRoomId(roomId);
        booking.setFirstName("Jane");
        booking.setLastName("Doe");
        booking.setGuestEmail(email);
        booking.setStatus(BookingStatus.CONFIRMED);
        booking.setCheckIn(TODAY.plusDays(10));
        booking.setCheckOut(TODAY.plusDays(13));
        booking.setRoomChargeAmount(new BigDecimal("417.00"));
        return booking;
    }

    @Test
    void book_returnsTheEstimateAndAsksForAConfirmationEmail_whenTheGuestGaveAnAddress() {
        UUID roomId = UUID.randomUUID();
        PublicBookingRequest request = request(roomId, TODAY.plusDays(10), TODAY.plusDays(13));
        when(cardValidationService.validate(CARD)).thenReturn(MATCHED);
        Booking booking = confirmedBooking(roomId, " jane@example.com ");
        when(bookingService.createConfirmedBookingWithSource(request.toBookingRequest(), BookingSource.ONLINE, MATCHED))
                .thenReturn(booking);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room(roomId, "106", "STANDARD", "139.00", List.of())));

        PublicBookingResponse response = service.book(request, TODAY);

        assertThat(response.estimate().estimatedTotal()).isEqualTo(new BigDecimal("475.88"));
        assertThat(response.estimate().lines()).extracting(l -> l.costCode())
                .containsExactly("ROOM", "SVC", "TAX_SALES", "TAX_OCC");
        ArgumentCaptor<BookingConfirmedEvent> sent = ArgumentCaptor.forClass(BookingConfirmedEvent.class);
        verify(eventPublisher).publish(sent.capture());
        BookingConfirmedEvent event = sent.getValue();
        assertThat(event.eventType()).isEqualTo("BookingConfirmed");
        assertThat(event.payload().bookingId()).isEqualTo(booking.getId().toString());
        assertThat(event.payload().guestEmail()).isEqualTo("jane@example.com");
        assertThat(event.payload().guestName()).isEqualTo("Jane Doe");
        assertThat(event.payload().roomNumber()).isEqualTo("106");
        assertThat(event.payload().nights()).isEqualTo(3);
        assertThat(event.payload().lines()).extracting(l -> l.costCode(), l -> l.amount())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ROOM", new BigDecimal("417.00")),
                        org.assertj.core.groups.Tuple.tuple("SVC", new BigDecimal("8.34")),
                        org.assertj.core.groups.Tuple.tuple("TAX_SALES", new BigDecimal("25.52")),
                        org.assertj.core.groups.Tuple.tuple("TAX_OCC", new BigDecimal("25.02")));
        assertThat(event.payload().estimatedTotal()).isEqualTo(new BigDecimal("475.88"));
    }

    @Test
    void book_withNoEmail_returnsTheEstimateButSendsNoEmailEvent() {
        UUID roomId = UUID.randomUUID();
        PublicBookingRequest request = request(roomId, TODAY.plusDays(10), TODAY.plusDays(13));
        when(cardValidationService.validate(CARD)).thenReturn(MATCHED);
        when(bookingService.createConfirmedBookingWithSource(request.toBookingRequest(), BookingSource.ONLINE, MATCHED))
                .thenReturn(confirmedBooking(roomId, "  "));
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room(roomId, "106", "STANDARD", "139.00", List.of())));

        PublicBookingResponse response = service.book(request, TODAY);

        assertThat(response.estimate().estimatedTotal()).isEqualTo(new BigDecimal("475.88"));
        verify(eventPublisher, never()).publish(any());
    }

    @Test
    void book_guestUnder18_rejectedBeforeTheCardIsCheckedOrAnyBookingMade() {
        UUID roomId = UUID.randomUUID();
        PublicBookingRequest underage = new PublicBookingRequest(roomId, TODAY.plusDays(1), TODAY.plusDays(2),
                "Jane", "Doe", "1234", TODAY.minusYears(17), "+1-555-0100", null, null, 2, 0, null, null, null, CARD);

        assertThatThrownBy(() -> service.book(underage, TODAY))
                .isInstanceOf(com.creditcard.booking.exception.GuestIdentityException.class);

        verify(cardValidationService, never()).validate(any());
        verify(bookingService, never()).createConfirmedBookingWithSource(any(), any(), any());
    }

    @Test
    void book_outsideOnlineRules_rejectedBeforeAnyBooking() {
        PublicBookingRequest request = request(UUID.randomUUID(), TODAY.minusDays(1), TODAY.plusDays(1));

        assertThatThrownBy(() -> service.book(request, TODAY)).isInstanceOf(BookingWindowException.class);

        verify(cardValidationService, never()).validate(any());
        verify(bookingService, never()).createConfirmedBookingWithSource(any(), any(), any());
    }

    @Test
    void book_cardNotVerified_rejectsTheBookingAndCreatesNothing() {
        PublicBookingRequest request = request(UUID.randomUUID(), TODAY.plusDays(1), TODAY.plusDays(2));
        when(cardValidationService.validate(CARD)).thenThrow(new CardNotVerifiedException());

        assertThatThrownBy(() -> service.book(request, TODAY)).isInstanceOf(CardNotVerifiedException.class)
                .hasMessageContaining("couldn't verify your card");

        verify(bookingService, never()).createConfirmedBookingWithSource(any(), any(), any());
    }

    @Test
    void book_cardCheckUnavailable_failsClosedAndCreatesNothing() {
        PublicBookingRequest request = request(UUID.randomUUID(), TODAY.plusDays(1), TODAY.plusDays(2));
        when(cardValidationService.validate(CARD)).thenThrow(new CardValidationUnavailableException());

        assertThatThrownBy(() -> service.book(request, TODAY)).isInstanceOf(CardValidationUnavailableException.class);

        verify(bookingService, never()).createConfirmedBookingWithSource(any(), any(), any());
    }

    @Test
    void book_roomGoneAfterBooking_throwsRoomNotFound() {
        UUID roomId = UUID.randomUUID();
        Booking booking = new Booking();
        booking.setRoomId(roomId);
        booking.setCheckIn(TODAY.plusDays(1));
        booking.setCheckOut(TODAY.plusDays(2));
        when(cardValidationService.validate(CARD)).thenReturn(MATCHED);
        when(bookingService.createConfirmedBookingWithSource(eq(request(roomId, TODAY.plusDays(1), TODAY.plusDays(2)).toBookingRequest()),
                eq(BookingSource.ONLINE), eq(MATCHED))).thenReturn(booking);
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room(roomId, "102", "STANDARD", "129.00", List.of())))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.book(request(roomId, TODAY.plusDays(1), TODAY.plusDays(2)), TODAY))
                .isInstanceOf(RoomNotFoundException.class);
    }
}
