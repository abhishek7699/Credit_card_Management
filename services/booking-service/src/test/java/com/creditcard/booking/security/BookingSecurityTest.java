package com.creditcard.booking.security;

import com.creditcard.booking.controller.BookingController;
import com.creditcard.booking.controller.PublicBookingController;
import com.creditcard.booking.controller.RoomController;
import com.creditcard.booking.service.BookingService;
import com.creditcard.booking.service.OnlineBookingService;
import com.creditcard.booking.service.RoomAvailabilityService;
import com.creditcard.booking.service.RoomService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Hits booking-service's controllers directly (no gateway) with the real security chain and a real
 * signature-checking decoder: no/forged/expired/wrong-issuer token is 401, the wrong role is 403, and a
 * client-sent X-User-Role header counts for nothing.
 */
@WebMvcTest({BookingController.class, RoomController.class, PublicBookingController.class})
@Import({SecurityConfig.class, BookingSecurityTest.RealDecoder.class})
class BookingSecurityTest {

    @TestConfiguration
    static class RealDecoder {
        @Bean
        JwtDecoder jwtDecoder() {
            return TestJwts.decoder();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private BookingService bookingService;
    @MockBean
    private RoomService roomService;
    @MockBean
    private RoomAvailabilityService roomAvailabilityService;
    @MockBean
    private OnlineBookingService onlineBookingService;

    private static final String BOARD = "/api/v1/rooms/board";
    private static final String BOOKINGS = "/api/v1/bookings";

    private static MockHttpServletRequestBuilder bearer(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    // ── 401: no token, forged, expired, wrong issuer ────────────────────────────────────────────

    @Test
    void staffRoute_withNoToken_is401() throws Exception {
        mockMvc.perform(get(BOARD)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(BOOKINGS + "/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
        mockMvc.perform(post(BOOKINGS).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(patch("/api/v1/rooms/" + UUID.randomUUID() + "/status")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void roleHeaderWithoutToken_is401_theHeaderIsNeverTrusted() throws Exception {
        mockMvc.perform(get(BOARD).header("X-User-Role", "ADMIN")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(BOOKINGS).header("X-User-Role", "FRONT_DESK")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void forgedToken_signedByAnotherKey_is401() throws Exception {
        mockMvc.perform(bearer(get(BOARD), TestJwts.forged("ADMIN"))).andExpect(status().isUnauthorized());
        mockMvc.perform(bearer(post(BOOKINGS).contentType(MediaType.APPLICATION_JSON).content("{}"),
                TestJwts.forged("FRONT_DESK"))).andExpect(status().isUnauthorized());
    }

    @Test
    void garbageToken_is401() throws Exception {
        mockMvc.perform(bearer(get(BOARD), "not.a.jwt")).andExpect(status().isUnauthorized());
    }

    @Test
    void expiredToken_is401() throws Exception {
        mockMvc.perform(bearer(get(BOARD), TestJwts.expired("ADMIN"))).andExpect(status().isUnauthorized());
    }

    @Test
    void tokenFromAnotherIssuer_is401() throws Exception {
        mockMvc.perform(bearer(get(BOARD), TestJwts.wrongIssuer("ADMIN"))).andExpect(status().isUnauthorized());
    }

    // ── 403: valid token, wrong role (and a role header cannot upgrade it) ──────────────────────

    @Test
    void housekeeping_cannotCreateBookingOrCheckIn_is403() throws Exception {
        String token = TestJwts.token("HOUSEKEEPING");
        mockMvc.perform(bearer(post(BOOKINGS).contentType(MediaType.APPLICATION_JSON).content("{}"), token))
                .andExpect(status().isForbidden());
        mockMvc.perform(bearer(post(BOOKINGS + "/" + UUID.randomUUID() + "/check-in"), token))
                .andExpect(status().isForbidden());
    }

    @Test
    void roleHeaderCannotUpgradeATokenRole_is403() throws Exception {
        mockMvc.perform(bearer(post(BOOKINGS).header("X-User-Role", "ADMIN")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"), TestJwts.token("HOUSEKEEPING")))
                .andExpect(status().isForbidden());
    }

    @Test
    void frontDesk_cannotUpdateRoomStatus_is403() throws Exception {
        mockMvc.perform(bearer(patch("/api/v1/rooms/" + UUID.randomUUID() + "/status")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"), TestJwts.token("FRONT_DESK")))
                .andExpect(status().isForbidden());
    }

    @Test
    void merchant_hasNoAccessToStaffRoutes_is403() throws Exception {
        String token = TestJwts.token("MERCHANT");
        mockMvc.perform(bearer(get(BOARD), token)).andExpect(status().isForbidden());
        mockMvc.perform(bearer(get(BOOKINGS + "/" + UUID.randomUUID()), token)).andExpect(status().isForbidden());
    }

    // ── 200: right role ─────────────────────────────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {"FRONT_DESK", "HOUSEKEEPING", "ADMIN"})
    void board_isOpenToAllStaffRoles(String role) throws Exception {
        mockMvc.perform(bearer(get(BOARD), TestJwts.token(role))).andExpect(status().isOk());
    }

    // ── public guest routes stay public ─────────────────────────────────────────────────────────

    @Test
    void publicRoutes_needNoToken() throws Exception {
        mockMvc.perform(get("/api/v1/public/availability")
                        .param("checkIn", "2030-01-10").param("checkOut", "2030-01-12"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/public/estimate").param("roomId", UUID.randomUUID().toString())
                        .param("checkIn", "2030-01-10").param("checkOut", "2030-01-12"))
                .andExpect(status().isOk());
    }

    @Test
    void publicBookingPost_needsNoToken() throws Exception {
        // Reaches validation (400 for the empty body), not the security chain (401).
        mockMvc.perform(post("/api/v1/public/bookings").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void otherPublicPaths_areNotOpen() throws Exception {
        mockMvc.perform(get("/api/v1/public/anything-else")).andExpect(status().isUnauthorized());
    }

    @Test
    void apiDocs_areClosedByDefault() throws Exception {
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isUnauthorized());
    }
}
