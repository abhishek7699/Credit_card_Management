package com.creditcard.booking.controller;

import com.creditcard.booking.controller.dto.CardDetails;
import com.creditcard.booking.domain.Booking;
import com.creditcard.booking.domain.BookingStatus;
import com.creditcard.booking.domain.Charge;
import com.creditcard.booking.domain.ChargeType;
import com.creditcard.booking.exception.BookingNotFoundException;
import com.creditcard.booking.exception.CardRequiredException;
import com.creditcard.booking.exception.InvalidBookingStateException;
import com.creditcard.booking.exception.RoomNotFoundException;
import com.creditcard.booking.exception.RoomNotBookableException;
import com.creditcard.booking.exception.RoomUnavailableException;
import com.creditcard.booking.service.BookingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(BookingController.class)
@org.springframework.context.annotation.Import(com.creditcard.booking.security.SecurityConfig.class)
@org.springframework.security.test.context.support.WithMockUser(authorities = "ROLE_ADMIN")
class BookingControllerTest {

    @MockBean
    private org.springframework.security.oauth2.jwt.JwtDecoder jwtDecoder;

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private BookingService bookingService;

    private static Booking confirmedBooking(UUID roomId) {
        Booking booking = new Booking();
        booking.setRoomId(roomId);
        booking.setFirstName("Jane");
        booking.setLastName("Doe");
        booking.setGovIdLast4("1234");
        booking.setDateOfBirth(LocalDate.of(1990, 5, 17));
        booking.setGuestPhone("+1-555-0100");
        booking.setCheckIn(LocalDate.of(2026, 11, 1));
        booking.setCheckOut(LocalDate.of(2026, 11, 3));
        booking.setStatus(BookingStatus.CONFIRMED);
        booking.setRoomChargeAmount(new BigDecimal("200.00"));
        return booking;
    }

    private static String bookingRequestJson(UUID roomId) {
        return """
                {
                  "roomId": "%s",
                  "checkIn": "2026-11-01",
                  "checkOut": "2026-11-03",
                  "firstName":"Jane","lastName":"Doe","govIdLast4":"1234","dateOfBirth":"1990-05-17",
                  "guestPhone": "+1-555-0100"
                }
                """.formatted(roomId);
    }

    @Test
    void validRequest_returns201Confirmed() throws Exception {
        UUID roomId = UUID.randomUUID();
        Booking booking = confirmedBooking(roomId);
        when(bookingService.createConfirmedBooking(any(), any())).thenReturn(booking);

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingRequestJson(roomId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    @Test
    void idempotencyKeyHeaderIsPassedToService() throws Exception {
        UUID roomId = UUID.randomUUID();
        when(bookingService.createConfirmedBooking(any(), any())).thenReturn(confirmedBooking(roomId));

        mockMvc.perform(post("/api/v1/bookings")
                        .header("Idempotency-Key", "front-desk-42")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingRequestJson(roomId)))
                .andExpect(status().isCreated());

        verify(bookingService).createConfirmedBooking(eq("front-desk-42"), any());
    }

    @Test
    void blankIdempotencyKeyIsTreatedAsAbsent() throws Exception {
        UUID roomId = UUID.randomUUID();
        when(bookingService.createConfirmedBooking(any(), any())).thenReturn(confirmedBooking(roomId));

        mockMvc.perform(post("/api/v1/bookings")
                        .header("Idempotency-Key", "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingRequestJson(roomId)))
                .andExpect(status().isCreated());

        verify(bookingService).createConfirmedBooking(isNull(), any());
    }

    @Test
    void overlongIdempotencyKey_returns400AndCreatesNothing() throws Exception {
        mockMvc.perform(post("/api/v1/bookings")
                        .header("Idempotency-Key", "k".repeat(256))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingRequestJson(UUID.randomUUID())))
                .andExpect(status().isBadRequest());

        verify(bookingService, never()).createConfirmedBooking(any(), any());
    }

    @Test
    void nonexistentRoom_returns404() throws Exception {
        UUID roomId = UUID.randomUUID();
        when(bookingService.createConfirmedBooking(any(), any())).thenThrow(new RoomNotFoundException(roomId));

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingRequestJson(roomId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void roomUnavailable_returns409() throws Exception {
        UUID roomId = UUID.randomUUID();
        when(bookingService.createConfirmedBooking(any(), any())).thenThrow(
                new RoomUnavailableException(roomId, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3)));

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingRequestJson(roomId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void roomNotBookable_returns409WithTheReason() throws Exception {
        UUID roomId = UUID.randomUUID();
        when(bookingService.createConfirmedBooking(any(), any())).thenThrow(
                new RoomNotBookableException("Room 101 is under maintenance and cannot be booked"));

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingRequestJson(roomId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("Room 101 is under maintenance and cannot be booked"));
    }

    @Test
    void missingFirstName_returns400WithFieldError() throws Exception {
        UUID roomId = UUID.randomUUID();
        String json = """
                {
                  "roomId": "%s",
                  "checkIn": "2026-11-01",
                  "checkOut": "2026-11-03",
                  "firstName":"","lastName":"-","govIdLast4":"1234","dateOfBirth":"1990-05-17",
                  "guestPhone": "+1-555-0100"
                }
                """.formatted(roomId);

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isBadRequest());
    }

    private static String requestWith(String firstName, String lastName, String last4, String dob) {
        return """
                {"roomId":"%s","checkIn":"2026-11-01","checkOut":"2026-11-03",
                 "firstName":%s,"lastName":%s,"govIdLast4":%s,"dateOfBirth":%s,"guestPhone":"+1-555-0100"}
                """.formatted(UUID.randomUUID(), firstName, lastName, last4, dob);
    }

    private org.springframework.test.web.servlet.ResultActions postJson(String json) throws Exception {
        return mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void missingNames_returnsFieldErrorsForBoth() throws Exception {
        postJson(requestWith("\"\"", "null", "\"1234\"", "\"1990-05-17\""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.firstName").exists())
                .andExpect(jsonPath("$.lastName").exists());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"123", "12345", "12-4", "12 4", "", "abcé"})
    void badGovIdLast4_returns400OnThatField(String last4) throws Exception {
        postJson(requestWith("\"Jane\"", "\"Doe\"", "\"" + last4 + "\"", "\"1990-05-17\""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.govIdLast4").exists());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"1234", "ab12", "ABcd", "A1b2"})
    void goodGovIdLast4_isAccepted(String last4) throws Exception {
        when(bookingService.createConfirmedBooking(any(), any())).thenReturn(confirmedBooking(UUID.randomUUID()));
        postJson(requestWith("\"Jane\"", "\"Doe\"", "\"" + last4 + "\"", "\"1990-05-17\""))
                .andExpect(status().isCreated());
    }

    @Test
    void dateOfBirthMissingOrInTheFuture_returns400OnThatField() throws Exception {
        postJson(requestWith("\"Jane\"", "\"Doe\"", "\"1234\"", "null"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.dateOfBirth").exists());
        postJson(requestWith("\"Jane\"", "\"Doe\"", "\"1234\"", "\"" + LocalDate.now().plusDays(1) + "\""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.dateOfBirth").value("Must be a date in the past"));
    }

    @Test
    void unparseableDateOfBirth_returns400NamingTheFieldWithoutEchoingTheValue() throws Exception {
        String response = postJson(requestWith("\"Jane\"", "\"Doe\"", "\"1234\"", "\"not-a-date-9876\""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.dateOfBirth").value("Invalid value"))
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(response).doesNotContain("9876");
    }

    @Test
    void guestUnderMinimumAge_returns400OnDateOfBirthWithoutEchoingTheDate() throws Exception {
        when(bookingService.createConfirmedBooking(any(), any()))
                .thenThrow(new com.creditcard.booking.exception.GuestIdentityException(
                        "dateOfBirth", "The guest must be at least 18 years old"));
        String response = postJson(requestWith("\"Jane\"", "\"Doe\"", "\"1234\"", "\"2015-03-04\""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.dateOfBirth").value("The guest must be at least 18 years old"))
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(response).doesNotContain("2015");
    }

    /** The role comes from the verified token's authorities, never a header. */
    private static org.springframework.test.web.servlet.request.RequestPostProcessor asRole(String role) {
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"FRONT_DESK", "ADMIN"})
    void getById_frontDeskAndAdmin_seeLast4AndDateOfBirth(String role) throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.getById(bookingId)).thenReturn(confirmedBooking(UUID.randomUUID()));

        mockMvc.perform(get("/api/v1/bookings/" + bookingId).with(asRole(role)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.govIdLast4").value("1234"))
                .andExpect(jsonPath("$.dateOfBirth").value("1990-05-17"));
    }

    @Test
    void getById_housekeeping_neverSeesLast4OrDateOfBirth() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.getById(bookingId)).thenReturn(confirmedBooking(UUID.randomUUID()));

        String body = mockMvc.perform(get("/api/v1/bookings/" + bookingId).with(asRole("HOUSEKEEPING")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.firstName").value("Jane"))
                .andExpect(jsonPath("$.govIdLast4").value(nullValue()))
                .andExpect(jsonPath("$.dateOfBirth").value(nullValue()))
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(body).doesNotContain("1234").doesNotContain("1990");
    }

    @Test
    void create_asFrontDesk_returnsIdentityInTheResponse() throws Exception {
        when(bookingService.createConfirmedBooking(any(), any())).thenReturn(confirmedBooking(UUID.randomUUID()));

        mockMvc.perform(post("/api/v1/bookings").with(asRole("FRONT_DESK"))
                        .contentType(MediaType.APPLICATION_JSON).content(bookingRequestJson(UUID.randomUUID())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.govIdLast4").value("1234"));
    }

    @Test
    void sensitiveFields_areMaskedInToString() {
        var request = new com.creditcard.booking.controller.dto.BookingRequest(UUID.randomUUID(),
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3), "Jane", "Doe", "9876",
                LocalDate.of(1990, 5, 17), "+1-555-0100", null, null, null, null, null, null, null);
        Booking booking = confirmedBooking(UUID.randomUUID());
        booking.setGovIdLast4("9876");
        var detail = new com.creditcard.booking.controller.dto.BookingDetailResponse(UUID.randomUUID(), UUID.randomUUID(),
                BookingStatus.CONFIRMED, null, "Jane", "Doe", "9876", LocalDate.of(1990, 5, 17), "p", null, null,
                1, 0, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3), null, null, null, List.of(), BigDecimal.ZERO);

        for (String text : List.of(request.toString(), booking.toString(), detail.toString())) {
            org.assertj.core.api.Assertions.assertThat(text).doesNotContain("9876").doesNotContain("1990");
        }
    }

    @Test
    void missingGuestPhone_returns400() throws Exception {
        UUID roomId = UUID.randomUUID();
        String json = """
                {
                  "roomId": "%s",
                  "checkIn": "2026-11-01",
                  "checkOut": "2026-11-03",
                  "firstName":"Jane","lastName":"Doe","govIdLast4":"1234","dateOfBirth":"1990-05-17",
                  "guestPhone": ""
                }
                """.formatted(roomId);

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getById_found_returnsDetail() throws Exception {
        UUID bookingId = UUID.randomUUID();
        Booking booking = confirmedBooking(UUID.randomUUID());
        when(bookingService.getById(bookingId)).thenReturn(booking);

        mockMvc.perform(get("/api/v1/bookings/" + bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.firstName").value("Jane"))
                .andExpect(jsonPath("$.lastName").value("Doe"))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    @Test
    void getById_notFound_returns404() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.getById(bookingId)).thenThrow(new BookingNotFoundException(bookingId));

        mockMvc.perform(get("/api/v1/bookings/" + bookingId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void checkIn_succeeds_returns200CheckedIn() throws Exception {
        UUID bookingId = UUID.randomUUID();
        Booking checkedIn = confirmedBooking(UUID.randomUUID());
        checkedIn.setStatus(BookingStatus.CHECKED_IN);
        when(bookingService.checkIn(bookingId)).thenReturn(checkedIn);

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/check-in"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHECKED_IN"));
    }

    @Test
    void checkIn_invalidState_returns409() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.checkIn(bookingId))
                .thenThrow(new InvalidBookingStateException(bookingId, "booking must be CONFIRMED"));

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/check-in"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void checkIn_bookingNotFound_returns404() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.checkIn(bookingId)).thenThrow(new BookingNotFoundException(bookingId));

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/check-in"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void checkOut_noBody_zeroBalance_returns200CheckedOut() throws Exception {
        UUID bookingId = UUID.randomUUID();
        Booking checkedOut = confirmedBooking(UUID.randomUUID());
        checkedOut.setStatus(BookingStatus.CHECKED_OUT);
        when(bookingService.checkOut(eq(bookingId), isNull())).thenReturn(checkedOut);

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/check-out"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHECKED_OUT"));
    }

    @Test
    void checkOut_emptyBody_zeroBalance_returns200CheckedOut() throws Exception {
        UUID bookingId = UUID.randomUUID();
        Booking checkedOut = confirmedBooking(UUID.randomUUID());
        checkedOut.setStatus(BookingStatus.CHECKED_OUT);
        when(bookingService.checkOut(eq(bookingId), isNull())).thenReturn(checkedOut);

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/check-out")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHECKED_OUT"));
    }

    @Test
    void checkOut_withCard_balanceDue_returns200CheckoutPending() throws Exception {
        UUID bookingId = UUID.randomUUID();
        Booking pending = confirmedBooking(UUID.randomUUID());
        pending.setStatus(BookingStatus.CHECKOUT_PENDING);
        when(bookingService.checkOut(eq(bookingId), any(CardDetails.class))).thenReturn(pending);

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/check-out")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"card": {"cardNumber": "4111111111111111", "expiry": "12/30",
                                          "cvv": "123", "cardholderName": "Jane Doe"}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHECKOUT_PENDING"));
    }

    @Test
    void checkOut_invalidState_returns409() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.checkOut(eq(bookingId), isNull()))
                .thenThrow(new InvalidBookingStateException(bookingId, "booking must be CHECKED_IN"));

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/check-out"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void checkOut_balanceDueNoCard_returns400() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.checkOut(eq(bookingId), isNull()))
                .thenThrow(new CardRequiredException(bookingId, new BigDecimal("24.50")));

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/check-out"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }

    // ── charges (layer 2c) ──────────────────────────────────────────────────────

    private static Charge charge(UUID bookingId, ChargeType type, String description, String amount) {
        Charge charge = new Charge();
        ReflectionTestUtils.setField(charge, "id", UUID.randomUUID());
        charge.setBookingId(bookingId);
        charge.setType(type);
        charge.setDescription(description);
        charge.setAmount(new BigDecimal(amount));
        ReflectionTestUtils.setField(charge, "createdAt", Instant.parse("2026-10-30T18:04:11Z"));
        return charge;
    }

    @Test
    void addCharge_validRequest_returns201() throws Exception {
        UUID bookingId = UUID.randomUUID();
        Charge saved = charge(bookingId, ChargeType.ROOM_SERVICE, "Club sandwich", "18.50");
        when(bookingService.addCharge(eq(bookingId), any())).thenReturn(saved);

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/charges")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type": "ROOM_SERVICE", "description": "Club sandwich", "amount": 18.50}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("ROOM_SERVICE"))
                .andExpect(jsonPath("$.description").value("Club sandwich"))
                .andExpect(jsonPath("$.amount").value(18.50));
    }

    @Test
    void addCharge_bookingNotCheckedIn_returns409() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.addCharge(eq(bookingId), any()))
                .thenThrow(new InvalidBookingStateException(bookingId, "booking must be CHECKED_IN to add a charge"));

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/charges")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type": "ROOM_SERVICE", "description": "Club sandwich", "amount": 18.50}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void addCharge_bookingNotFound_returns404() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.addCharge(eq(bookingId), any())).thenThrow(new BookingNotFoundException(bookingId));

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/charges")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type": "ROOM_SERVICE", "description": "Club sandwich", "amount": 18.50}
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void addCharge_missingDescription_returns400() throws Exception {
        UUID bookingId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/bookings/" + bookingId + "/charges")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type": "ROOM_SERVICE", "description": "", "amount": 18.50}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getCharges_returnsOrderedList() throws Exception {
        UUID bookingId = UUID.randomUUID();
        Charge first = charge(bookingId, ChargeType.ROOM_SERVICE, "Club sandwich", "18.50");
        Charge second = charge(bookingId, ChargeType.MINIBAR, "Two sodas", "6.00");
        when(bookingService.getCharges(bookingId)).thenReturn(List.of(first, second));

        mockMvc.perform(get("/api/v1/bookings/" + bookingId + "/charges"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].type").value("ROOM_SERVICE"))
                .andExpect(jsonPath("$[1].type").value("MINIBAR"));
    }

    @Test
    void getById_includesChargesAndBalanceDue() throws Exception {
        UUID bookingId = UUID.randomUUID();
        Booking booking = confirmedBooking(UUID.randomUUID());
        ReflectionTestUtils.setField(booking, "id", bookingId);
        booking.setStatus(BookingStatus.CHECKED_IN);
        Charge onlyCharge = charge(bookingId, ChargeType.MINIBAR, "Two sodas", "6.00");
        when(bookingService.getById(bookingId)).thenReturn(booking);
        when(bookingService.getCharges(bookingId)).thenReturn(List.of(onlyCharge));
        when(bookingService.getBalanceDue(booking)).thenReturn(new BigDecimal("6.00"));

        mockMvc.perform(get("/api/v1/bookings/" + bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.charges[0].description").value("Two sodas"))
                .andExpect(jsonPath("$.balanceDue").value(6.00));
    }
}
