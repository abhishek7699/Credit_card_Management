package com.creditcard.booking.controller.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** One bookable room for a guest's date range, with everything the guest sees about it.
 *  {@code total} is server-computed (nightlyRate x nights); the client never supplies a price.
 *  {@code view} and {@code bathroom} are codes (e.g. GARDEN, PRIVATE_BATHTUB) the client labels. */
public record PublicRoomOffer(
        UUID roomId,
        String roomNumber,
        String roomType,
        BigDecimal nightlyRate,
        BigDecimal total,
        List<String> included,
        String description,
        String bedType,
        int sizeSqm,
        int maxGuests,
        int floor,
        String view,
        String bathroom,
        List<String> amenities,
        boolean breakfastIncluded,
        List<PublicRoomPhoto> photos
) {
}
