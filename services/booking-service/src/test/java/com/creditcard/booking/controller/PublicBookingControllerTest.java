package com.creditcard.booking.controller;

import com.creditcard.booking.controller.dto.PublicAvailabilityResponse;
import com.creditcard.booking.controller.dto.PublicBookingResponse;
import com.creditcard.booking.controller.dto.PublicRoomFacets;
import com.creditcard.booking.controller.dto.PublicRoomOffer;
import com.creditcard.booking.controller.dto.PublicRoomPhoto;
import com.creditcard.booking.service.RoomSearchFilter;
import com.creditcard.booking.domain.BookingStatus;
import com.creditcard.booking.exception.BookingWindowException;
import com.creditcard.booking.exception.CardNotVerifiedException;
import com.creditcard.booking.exception.CardValidationUnavailableException;
import com.creditcard.booking.service.OnlineBookingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PublicBookingController.class)
@org.springframework.context.annotation.Import(com.creditcard.booking.security.SecurityConfig.class)
class PublicBookingControllerTest {

    /** Satisfies the resource-server config; these routes are public, so no token is ever sent or decoded. */
    @MockBean
    private org.springframework.security.oauth2.jwt.JwtDecoder jwtDecoder;

    private static final String VALID_BOOKING = """
            {"roomId":"%s","checkIn":"2030-01-10","checkOut":"2030-01-12",
             "firstName":"Jane","lastName":"Doe","govIdLast4":"1234","dateOfBirth":"1990-05-17","guestPhone":"+1-555-0100",
             "card":{"cardNumber":"5102589999999913","expiry":"10/50","cvv":"6173","cardholderName":"Jane Doe"}}
            """.formatted(UUID.randomUUID());

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private OnlineBookingService onlineBookingService;

    @Test
    void availability_returnsRoomsWithTotalsAndIncluded() throws Exception {
        PublicRoomOffer offer = new PublicRoomOffer(UUID.randomUUID(), "201", "DELUXE",
                new BigDecimal("179.00"), new BigDecimal("358.00"), List.of("Wi-Fi", "Breakfast"),
                "A spacious room.", "King bed", 32, 2, 2, "GARDEN", "PRIVATE_BATHTUB",
                List.of("WIFI", "TV"), true, List.of(new PublicRoomPhoto("/rooms/a.svg", "Room 201")));
        when(onlineBookingService.search(eq(LocalDate.of(2030, 1, 10)), eq(LocalDate.of(2030, 1, 12)), any(), any()))
                .thenReturn(new PublicAvailabilityResponse(LocalDate.of(2030, 1, 10), LocalDate.of(2030, 1, 12), 2,
                        List.of(offer), 5, new PublicRoomFacets(List.of("DELUXE"), List.of("GARDEN"), 4,
                        new BigDecimal("119.00"), new BigDecimal("349.00"))));

        mockMvc.perform(get("/api/v1/public/availability")
                        .param("checkIn", "2030-01-10")
                        .param("checkOut", "2030-01-12"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nights").value(2))
                .andExpect(jsonPath("$.rooms[0].roomNumber").value("201"))
                .andExpect(jsonPath("$.rooms[0].total").value(358.00))
                .andExpect(jsonPath("$.rooms[0].included[1]").value("Breakfast"))
                .andExpect(jsonPath("$.rooms[0].view").value("GARDEN"))
                .andExpect(jsonPath("$.rooms[0].photos[0].url").value("/rooms/a.svg"))
                .andExpect(jsonPath("$.totalAvailable").value(5))
                .andExpect(jsonPath("$.facets.maxGuests").value(4));
    }

    @Test
    void availability_passesTheFiltersToTheService() throws Exception {
        when(onlineBookingService.search(any(), any(), any(), any())).thenReturn(new PublicAvailabilityResponse(
                LocalDate.of(2030, 1, 10), LocalDate.of(2030, 1, 12), 2, List.of(), 0,
                new PublicRoomFacets(List.of(), List.of(), 0, BigDecimal.ZERO, BigDecimal.ZERO)));

        mockMvc.perform(get("/api/v1/public/availability")
                        .param("checkIn", "2030-01-10").param("checkOut", "2030-01-12")
                        .param("roomType", "DELUXE").param("view", " ").param("guests", "3").param("maxPrice", "200"))
                .andExpect(status().isOk());

        verify(onlineBookingService).search(any(), any(), any(), eq(new RoomSearchFilter("DELUXE", null, 3, new BigDecimal("200"))));
    }

    @Test
    void availability_outsideOnlineRules_returns400WithTheReason() throws Exception {
        when(onlineBookingService.search(any(), any(), any(), any()))
                .thenThrow(new BookingWindowException("a stay can be at most 14 nights (requested 20)"));

        mockMvc.perform(get("/api/v1/public/availability")
                        .param("checkIn", "2030-01-10")
                        .param("checkOut", "2030-01-30"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("a stay can be at most 14 nights (requested 20)"));
    }

    @Test
    void book_returns201WithTheReferenceAndPayAtCheckout() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(onlineBookingService.book(any(), any())).thenReturn(new PublicBookingResponse(bookingId,
                BookingStatus.CONFIRMED, "102", "STANDARD", LocalDate.of(2030, 1, 10), LocalDate.of(2030, 1, 12),
                2, new BigDecimal("258.00"), true,
                new com.creditcard.booking.controller.dto.BillEstimate("USD", List.of(
                        new com.creditcard.booking.controller.dto.BillResponse.Line("ROOM", "Room charge", new BigDecimal("258.00"), false)),
                        new BigDecimal("258.00"), BigDecimal.ZERO, new BigDecimal("258.00"))));

        mockMvc.perform(post("/api/v1/public/bookings").contentType(APPLICATION_JSON).content(VALID_BOOKING))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.bookingId").value(bookingId.toString()))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.total").value(258.00))
                .andExpect(jsonPath("$.payAtCheckout").value(true))
                .andExpect(jsonPath("$.estimate.lines[0].costCode").value("ROOM"))
                .andExpect(jsonPath("$.estimate.estimatedTotal").value(258.00));
    }

    @Test
    void estimate_returnsTheItemizedLinesAndTotal() throws Exception {
        UUID roomId = UUID.randomUUID();
        when(onlineBookingService.estimate(eq(roomId), eq(LocalDate.of(2030, 1, 10)), eq(LocalDate.of(2030, 1, 13)), any()))
                .thenReturn(new com.creditcard.booking.controller.dto.PublicEstimateResponse(roomId, "106", "STANDARD",
                        LocalDate.of(2030, 1, 10), LocalDate.of(2030, 1, 13), 3,
                        new com.creditcard.booking.controller.dto.BillEstimate("USD", List.of(
                                new com.creditcard.booking.controller.dto.BillResponse.Line("ROOM", "Room charge", new BigDecimal("417.00"), false),
                                new com.creditcard.booking.controller.dto.BillResponse.Line("TAX_SALES", "Sales tax", new BigDecimal("25.52"), true)),
                                new BigDecimal("425.34"), new BigDecimal("50.54"), new BigDecimal("475.88"))));

        mockMvc.perform(get("/api/v1/public/estimate")
                        .param("roomId", roomId.toString())
                        .param("checkIn", "2030-01-10")
                        .param("checkOut", "2030-01-13"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roomNumber").value("106"))
                .andExpect(jsonPath("$.nights").value(3))
                .andExpect(jsonPath("$.estimate.lines[0].costCode").value("ROOM"))
                .andExpect(jsonPath("$.estimate.lines[1].tax").value(true))
                .andExpect(jsonPath("$.estimate.estimatedTotal").value(475.88));
    }

    @Test
    void estimate_missingDates_returns400() throws Exception {
        mockMvc.perform(get("/api/v1/public/estimate").param("roomId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void book_missingNames_returns400() throws Exception {
        String body = """
                {"roomId":"%s","checkIn":"2030-01-10","checkOut":"2030-01-12","guestPhone":"+1-555-0100"}
                """.formatted(UUID.randomUUID());

        mockMvc.perform(post("/api/v1/public/bookings").contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void book_badIdentityFields_return400WithAFieldErrorForEach() throws Exception {
        String body = """
                {"roomId":"%s","checkIn":"2030-01-10","checkOut":"2030-01-12",
                 "firstName":"","lastName":"Doe","govIdLast4":"12","dateOfBirth":"2999-01-01","guestPhone":"+1-555-0100",
                 "card":{"cardNumber":"5102589999999913","expiry":"10/50","cvv":"123","cardholderName":"Jane Doe"}}
                """.formatted(UUID.randomUUID());

        mockMvc.perform(post("/api/v1/public/bookings").contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.firstName").exists())
                .andExpect(jsonPath("$.govIdLast4").exists())
                .andExpect(jsonPath("$.dateOfBirth").exists());
    }

    @Test
    void book_missingCard_returns400AndNeverReachesTheService() throws Exception {
        String body = """
                {"roomId":"%s","checkIn":"2030-01-10","checkOut":"2030-01-12",
                 "firstName":"Jane","lastName":"Doe","govIdLast4":"1234","dateOfBirth":"1990-05-17","guestPhone":"+1-555-0100"}
                """.formatted(UUID.randomUUID());

        mockMvc.perform(post("/api/v1/public/bookings").contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.card").exists());
        org.mockito.Mockito.verifyNoInteractions(onlineBookingService);
    }

    @Test
    void book_blankCvv_returns400_andTheResponseNeverEchoesTheCard() throws Exception {
        String body = VALID_BOOKING.replace("\"cvv\":\"6173\"", "\"cvv\":\"\"");

        mockMvc.perform(post("/api/v1/public/bookings").contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("5102589999999913"))));
    }

    @Test
    void book_cardNotVerified_returns422WithAClearMessage() throws Exception {
        when(onlineBookingService.book(any(), any())).thenThrow(new CardNotVerifiedException());

        mockMvc.perform(post("/api/v1/public/bookings").contentType(APPLICATION_JSON).content(VALID_BOOKING))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value(
                        "We couldn't verify your card. Please check the card details or use a different card."));
    }

    @Test
    void book_cardCheckUnavailable_returns503WithARetryMessage() throws Exception {
        when(onlineBookingService.book(any(), any())).thenThrow(new CardValidationUnavailableException());

        mockMvc.perform(post("/api/v1/public/bookings").contentType(APPLICATION_JSON).content(VALID_BOOKING))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("We couldn't check your card right now. Please try again in a moment."));
    }
}
