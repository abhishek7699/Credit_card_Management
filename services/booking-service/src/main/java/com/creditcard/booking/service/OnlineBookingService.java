package com.creditcard.booking.service;

import com.creditcard.booking.controller.dto.PublicAvailabilityResponse;
import com.creditcard.booking.controller.dto.PublicBookingRequest;
import com.creditcard.booking.controller.dto.PublicBookingResponse;
import com.creditcard.booking.controller.dto.PublicRoomFacets;
import com.creditcard.booking.controller.dto.PublicRoomOffer;
import com.creditcard.booking.controller.dto.PublicRoomPhoto;
import com.creditcard.booking.domain.Booking;
import com.creditcard.booking.domain.BookingSource;
import com.creditcard.booking.domain.Room;
import com.creditcard.booking.exception.BookingWindowException;
import com.creditcard.booking.exception.RoomNotFoundException;
import com.creditcard.booking.repository.RoomRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;

/**
 * Guest-facing search and booking. Every rule and price is decided here, on the
 * server: the client picks a room and dates, and the total is always nightlyRate x
 * nights. The booking itself goes through the same {@link BookingService} path as a
 * staff booking, tagged {@link BookingSource#ONLINE}, so it is paid at checkout.
 */
@Service
public class OnlineBookingService {

    private final RoomAvailabilityService roomAvailabilityService;
    private final BookingService bookingService;
    private final RoomRepository roomRepository;
    private final OnlineBookingPolicy policy;
    private final GuestIdentityPolicy guestIdentityPolicy;
    private final CardValidationService cardValidationService;

    public OnlineBookingService(RoomAvailabilityService roomAvailabilityService,
                                BookingService bookingService,
                                RoomRepository roomRepository,
                                OnlineBookingPolicy policy,
                                GuestIdentityPolicy guestIdentityPolicy,
                                CardValidationService cardValidationService) {
        this.roomAvailabilityService = roomAvailabilityService;
        this.bookingService = bookingService;
        this.roomRepository = roomRepository;
        this.policy = policy;
        this.guestIdentityPolicy = guestIdentityPolicy;
        this.cardValidationService = cardValidationService;
    }

    /** Display order for amenities, so every room lists them the same way. */
    private static final List<String> AMENITY_ORDER =
            List.of("WIFI", "TV", "AIR_CONDITIONING", "MINIBAR", "DESK");

    /** Available rooms for the range that match the filters, each with its total for the stay and
     *  its details, plus the facets (computed before filtering) the guest can filter by. */
    public PublicAvailabilityResponse search(LocalDate checkIn, LocalDate checkOut, LocalDate today,
                                             RoomSearchFilter filter) {
        policy.validate(checkIn, checkOut, today);
        if (filter.guests() != null && filter.guests() < 1) {
            throw new BookingWindowException("guests must be at least 1");
        }
        long nights = nights(checkIn, checkOut);
        List<Room> free = roomAvailabilityService.findAvailable(checkIn, checkOut);
        List<PublicRoomOffer> rooms = free.stream()
                .filter(filter::matches)
                .map(room -> toOffer(room, nights))
                .toList();
        return new PublicAvailabilityResponse(checkIn, checkOut, nights, rooms, free.size(), facets(free));
    }

    /** As {@link #search(LocalDate, LocalDate, LocalDate, RoomSearchFilter)} with no filters. */
    public PublicAvailabilityResponse search(LocalDate checkIn, LocalDate checkOut, LocalDate today) {
        return search(checkIn, checkOut, today, RoomSearchFilter.NONE);
    }

    private static PublicRoomFacets facets(List<Room> free) {
        List<String> types = free.stream().map(Room::getRoomType).distinct().sorted().toList();
        List<String> views = free.stream().map(Room::getRoomView).distinct().sorted().toList();
        int maxGuests = free.stream().mapToInt(Room::getMaxGuests).max().orElse(0);
        BigDecimal min = free.stream().map(Room::getNightlyRate).min(Comparator.naturalOrder()).orElse(BigDecimal.ZERO);
        BigDecimal max = free.stream().map(Room::getNightlyRate).max(Comparator.naturalOrder()).orElse(BigDecimal.ZERO);
        return new PublicRoomFacets(types, views, maxGuests, min, max);
    }

    /** Books the requested room for the guest. The card is checked first, with no charge (a failed
     *  check throws CardNotVerifiedException 422, an unavailable one 503, and nothing is stored), and
     *  only its verdict, referenceId and last 4 digits are kept on the booking. The check runs before
     *  the booking's database transaction opens, so no transaction waits on Mastercard. Throws
     *  RoomUnavailableException (409) if the room was taken, the same as for a staff booking. */
    public PublicBookingResponse book(PublicBookingRequest request, LocalDate today) {
        policy.validate(request.checkIn(), request.checkOut(), today);
        checkCapacity(request);
        guestIdentityPolicy.validate(request.dateOfBirth(), today);
        CardValidationResult cardCheck = cardValidationService.validate(request.card());
        Booking booking = bookingService.createConfirmedBookingWithSource(
                request.toBookingRequest(), BookingSource.ONLINE, cardCheck);
        Room room = roomRepository.findById(booking.getRoomId())
                .orElseThrow(() -> new RoomNotFoundException(booking.getRoomId()));
        return new PublicBookingResponse(
                booking.getId(),
                booking.getStatus(),
                room.getRoomNumber(),
                room.getRoomType(),
                booking.getCheckIn(),
                booking.getCheckOut(),
                nights(booking.getCheckIn(), booking.getCheckOut()),
                booking.getRoomChargeAmount(),
                true);
    }

    /** A room sleeps at most {@code maxGuests} people in total; refused before the card is checked. */
    private void checkCapacity(PublicBookingRequest request) {
        Room room = roomRepository.findById(request.roomId())
                .orElseThrow(() -> new RoomNotFoundException(request.roomId()));
        int guests = (request.adults() != null ? request.adults() : 1)
                + (request.children() != null ? request.children() : 0);
        if (guests > room.getMaxGuests()) {
            throw new BookingWindowException("room " + room.getRoomNumber() + " sleeps at most "
                    + room.getMaxGuests() + " guests (requested " + guests + ")");
        }
    }

    private static PublicRoomOffer toOffer(Room room, long nights) {
        BigDecimal total = room.getNightlyRate().multiply(BigDecimal.valueOf(nights));
        List<String> amenities = room.getAmenities().stream()
                .sorted(Comparator.comparingInt(a -> AMENITY_ORDER.contains(a) ? AMENITY_ORDER.indexOf(a) : AMENITY_ORDER.size()))
                .toList();
        List<PublicRoomPhoto> photos = room.getPhotos().stream()
                .map(p -> new PublicRoomPhoto(p.getUrl(), p.getAlt()))
                .toList();
        return new PublicRoomOffer(room.getId(), room.getRoomNumber(), room.getRoomType(),
                room.getNightlyRate(), total, room.getIncluded(), room.getDescription(), room.getBedType(),
                room.getSizeSqm(), room.getMaxGuests(), room.getFloor(), room.getRoomView(), room.getBathroom(),
                amenities, room.getIncluded().contains("Breakfast"), photos);
    }

    private static long nights(LocalDate checkIn, LocalDate checkOut) {
        return ChronoUnit.DAYS.between(checkIn, checkOut);
    }
}
