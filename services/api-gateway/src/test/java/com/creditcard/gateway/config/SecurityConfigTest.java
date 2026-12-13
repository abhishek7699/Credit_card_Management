package com.creditcard.gateway.config;

import com.creditcard.gateway.config.logging.PanMaskingFilter;
import com.creditcard.gateway.exception.GatewayAuthExceptionHandler;
import com.creditcard.gateway.fallback.FallbackController;
import com.creditcard.gateway.filter.AuditLoggingFilter;
import com.creditcard.gateway.filter.IdentityPropagationFilter;
import com.creditcard.gateway.filter.MerchantScopeEnforcementFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.WebFluxTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt;

@WebFluxTest(controllers = FallbackController.class)
@Import({SecurityConfig.class, GatewayAuthExceptionHandler.class,
         AuditLoggingFilter.class, IdentityPropagationFilter.class,
         MerchantScopeEnforcementFilter.class})
class SecurityConfigTest {

    @Autowired
    private WebTestClient webClient;

    // FallbackController now needs a MeterRegistry; see FallbackControllerTest
    // for why this must be the concrete SimpleMeterRegistry type with no
    // field initializer (both avoid distinct bean-resolution failures).
    @SpyBean
    private SimpleMeterRegistry meterRegistry;

    @MockBean
    private ReactiveJwtDecoder jwtDecoder;

    @MockBean
    private PanMaskingFilter panMaskingFilter;

    @Test
    void noToken_returns401() {
        webClient.post().uri("/api/v1/transactions")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void merchantToken_postTransactions_notForbidden() {
        webClient.mutateWith(mockJwt()
                        .authorities(() -> "ROLE_MERCHANT")
                        .jwt(j -> j.claim("sub", "merchant-001").claim("merchantId", "m-001")))
                .post().uri("/api/v1/transactions")
                .exchange()
                .expectStatus().isNotFound(); // 404 because no route handler in slice, but NOT 401/403
    }

    @Test
    void supportToken_postTransactions_returns403() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_SUPPORT"))
                .post().uri("/api/v1/transactions")
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void adminToken_allMerchantsSummary_notForbidden() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_ADMIN"))
                .get().uri("/api/v1/reporting/merchants/summary")
                .exchange()
                .expectStatus().isNotFound(); // not 401/403
    }

    @Test
    void merchantToken_allMerchantsSummary_returns403() {
        webClient.mutateWith(mockJwt()
                        .authorities(() -> "ROLE_MERCHANT")
                        .jwt(j -> j.claim("merchantId", "m-001")))
                .get().uri("/api/v1/reporting/merchants/summary")
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void noToken_actuatorHealth_notBlocked() {
        // WebFluxTest with controllers=FallbackController.class does not load actuator endpoints,
        // so /actuator/health returns 404. The key assertion is that security does NOT block it (no 401).
        webClient.get().uri("/actuator/health")
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void noToken_fallback_permitAll() {
        webClient.get().uri("/fallback/transaction")
                .exchange()
                .expectStatus().is5xxServerError(); // 503, not 401
    }

    @Test
    void merchantToken_settlementsRoute_returns403() {
        webClient.mutateWith(mockJwt()
                        .authorities(() -> "ROLE_MERCHANT")
                        .jwt(j -> j.claim("merchantId", "m-001")))
                .get().uri("/api/v1/reporting/settlements/batch-001")
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void frontDeskToken_roomSearch_notForbidden() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_FRONT_DESK"))
                .get().uri("/api/v1/rooms?checkIn=2026-11-01&checkOut=2026-11-03")
                .exchange()
                .expectStatus().isNotFound(); // not 401/403 — no booking-service in this slice
    }

    @Test
    void frontDeskToken_postBookings_notForbidden() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_FRONT_DESK"))
                .post().uri("/api/v1/bookings")
                .exchange()
                .expectStatus().isNotFound(); // not 401/403
    }

    @Test
    void merchantToken_bookingsRoute_returns403() {
        webClient.mutateWith(mockJwt()
                        .authorities(() -> "ROLE_MERCHANT")
                        .jwt(j -> j.claim("merchantId", "m-001")))
                .get().uri("/api/v1/bookings/00000000-0000-0000-0000-000000000000")
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void noToken_bookingsRoute_returns401() {
        webClient.get().uri("/api/v1/rooms?checkIn=2026-11-01&checkOut=2026-11-03")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void noToken_publicAvailability_notUnauthorized() {
        webClient.get().uri("/api/v1/public/availability?checkIn=2026-11-01&checkOut=2026-11-03")
                .exchange()
                .expectStatus().isNotFound(); // permitted by security; no booking-service in this slice
    }

    @Test
    void noToken_publicEstimate_notUnauthorized() {
        webClient.get().uri("/api/v1/public/estimate?roomId=00000000-0000-0000-0000-000000000000&checkIn=2026-11-01&checkOut=2026-11-03")
                .exchange()
                .expectStatus().isNotFound(); // permitted by security; no booking-service in this slice
    }

    @Test
    void noToken_publicEstimate_wrongMethod_returns401() {
        webClient.post().uri("/api/v1/public/estimate")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void noToken_publicBookings_notUnauthorized() {
        webClient.post().uri("/api/v1/public/bookings")
                .exchange()
                .expectStatus().isNotFound(); // permitted by security; no booking-service in this slice
    }

    @Test
    void noToken_otherPublicPath_returns401() {
        webClient.get().uri("/api/v1/public/anything-else")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void noToken_publicAvailability_wrongMethod_returns401() {
        webClient.post().uri("/api/v1/public/availability")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void housekeepingToken_getBooking_notForbidden() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_HOUSEKEEPING"))
                .get().uri("/api/v1/bookings/00000000-0000-0000-0000-000000000000")
                .exchange()
                .expectStatus().isNotFound(); // not 401/403 — no booking-service in this slice
    }

    @Test
    void housekeepingToken_getCharges_notForbidden() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_HOUSEKEEPING"))
                .get().uri("/api/v1/bookings/00000000-0000-0000-0000-000000000000/charges")
                .exchange()
                .expectStatus().isNotFound(); // not 401/403
    }

    @Test
    void merchantToken_getCharges_returns403() {
        webClient.mutateWith(mockJwt()
                        .authorities(() -> "ROLE_MERCHANT")
                        .jwt(j -> j.claim("merchantId", "m-001")))
                .get().uri("/api/v1/bookings/00000000-0000-0000-0000-000000000000/charges")
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void frontDeskToken_postCharges_notForbidden() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_FRONT_DESK"))
                .post().uri("/api/v1/bookings/00000000-0000-0000-0000-000000000000/charges")
                .exchange()
                .expectStatus().isNotFound(); // not 401/403
    }

    private static final String DASHBOARD_URI = "/api/v1/reports/dashboard?from=2026-12-01&to=2026-12-02";

    @Test
    void frontDeskToken_getDashboard_returns403() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_FRONT_DESK"))
                .get().uri(DASHBOARD_URI).exchange().expectStatus().isForbidden();
    }

    @Test
    void housekeepingSupportAndMerchantTokens_getDashboard_return403() {
        for (String role : new String[] {"ROLE_HOUSEKEEPING", "ROLE_SUPPORT", "ROLE_MERCHANT"}) {
            webClient.mutateWith(mockJwt().authorities(() -> role).jwt(j -> j.claim("merchantId", "m-001")))
                    .get().uri(DASHBOARD_URI).exchange().expectStatus().isForbidden();
        }
    }

    @Test
    void noToken_getDashboard_returns401() {
        webClient.get().uri(DASHBOARD_URI).exchange().expectStatus().isUnauthorized();
    }

    @Test
    void adminToken_getDashboard_notForbidden() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_ADMIN"))
                .get().uri(DASHBOARD_URI)
                .exchange()
                .expectStatus().value(s -> org.assertj.core.api.Assertions.assertThat(s).isNotIn(401, 403));
    }

    private static final String BILL_URI = "/api/v1/bookings/00000000-0000-0000-0000-000000000000/bill";

    @Test
    void frontDeskAndAdmin_getBill_notForbidden() {
        for (String role : new String[] {"ROLE_FRONT_DESK", "ROLE_ADMIN"}) {
            webClient.mutateWith(mockJwt().authorities(() -> role))
                    .get().uri(BILL_URI)
                    .exchange()
                    .expectStatus().value(s -> org.assertj.core.api.Assertions.assertThat(s).isNotIn(401, 403));
        }
    }

    @Test
    void housekeepingAndMerchant_getBill_returns403() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_HOUSEKEEPING"))
                .get().uri(BILL_URI).exchange().expectStatus().isForbidden();
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_MERCHANT").jwt(j -> j.claim("merchantId", "m-001")))
                .get().uri(BILL_URI).exchange().expectStatus().isForbidden();
    }

    private static final String STATUS_URI = "/api/v1/rooms/00000000-0000-0000-0000-000000000000/status";

    @Test
    void frontDeskToken_patchRoomStatus_returns403() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_FRONT_DESK"))
                .patch().uri(STATUS_URI)
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void housekeepingToken_patchRoomStatus_notForbidden() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_HOUSEKEEPING"))
                .patch().uri(STATUS_URI)
                .exchange()
                .expectStatus().isNotFound(); // not 401/403 — no booking-service in this slice
    }

    @Test
    void adminToken_patchRoomStatus_notForbidden() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_ADMIN"))
                .patch().uri(STATUS_URI)
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void frontDeskToken_getRoomBoard_notForbidden() {
        webClient.mutateWith(mockJwt().authorities(() -> "ROLE_FRONT_DESK"))
                .get().uri("/api/v1/rooms/board")
                .exchange()
                .expectStatus().isNotFound();
    }
}
