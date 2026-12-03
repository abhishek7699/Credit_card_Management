package com.creditcard.booking.controller.dto;

import java.time.LocalDate;
import java.util.List;

/** {@code rooms} are the free rooms that match the guest's filters; {@code totalAvailable} is how many
 *  were free before filtering, so the page can tell "nothing free" from "nothing matches". */
public record PublicAvailabilityResponse(LocalDate checkIn, LocalDate checkOut, long nights,
                                         List<PublicRoomOffer> rooms, int totalAvailable, PublicRoomFacets facets) {
}
