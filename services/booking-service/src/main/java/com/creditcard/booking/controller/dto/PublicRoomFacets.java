package com.creditcard.booking.controller.dto;

import java.math.BigDecimal;
import java.util.List;

/** What the guest can filter by, computed from every room free for the dates (before any filter),
 *  so the filter controls stay the same while the guest narrows the list. */
public record PublicRoomFacets(
        List<String> roomTypes,
        List<String> views,
        int maxGuests,
        BigDecimal minNightlyRate,
        BigDecimal maxNightlyRate
) {
}
