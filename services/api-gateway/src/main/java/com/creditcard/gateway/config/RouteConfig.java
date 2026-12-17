package com.creditcard.gateway.config;

import com.creditcard.gateway.filter.GrpcTransactionGatewayFilterFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;

@Configuration
public class RouteConfig {

    private final GrpcTransactionGatewayFilterFactory grpcFilter;
    private final KeyResolver keyResolver;
    private final RedisRateLimiter rateLimiter;

    @Value("${REPORTING_SERVICE_URL:http://reporting-service:8086}")
    private String reportingServiceUrl;

    @Value("${BOOKING_SERVICE_URL:http://booking-service:8080}")
    private String bookingServiceUrl;

    private final RedisRateLimiter publicRateLimiter;

    public RouteConfig(GrpcTransactionGatewayFilterFactory grpcFilter,
                       KeyResolver keyResolver,
                       RedisRateLimiter rateLimiter,
                       @Qualifier("publicRedisRateLimiter") RedisRateLimiter publicRateLimiter) {
        this.grpcFilter = grpcFilter;
        this.keyResolver = keyResolver;
        this.rateLimiter = rateLimiter;
        this.publicRateLimiter = publicRateLimiter;
    }

    @Bean
    public RouteLocator gatewayRoutes(RouteLocatorBuilder builder) {
        return builder.routes()

                // ── Transaction submit (POST) → gRPC InitiateTransaction ────────────
                .route("transaction-submit", r -> r
                        .path("/api/v1/transactions")
                        .and().method(HttpMethod.POST)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("transaction-service-cb")
                                        .setFallbackUri("forward:/fallback/transaction"))
                                .filter(grpcFilter.apply(config -> config.setOperation("INITIATE"))))
                        .uri("http://localhost"))

                // ── Transaction get (GET) → gRPC GetTransaction ──────────────────────
                .route("transaction-get", r -> r
                        .path("/api/v1/transactions/{id}")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("transaction-service-cb")
                                        .setFallbackUri("forward:/fallback/transaction"))
                                .filter(grpcFilter.apply(config -> config.setOperation("GET"))))
                        .uri("http://localhost"))

                // ── Transaction void / refund (POST) → gRPC VoidTransaction / RefundTransaction ──
                // MERCHANT (own transactions) and ADMIN only: SecurityConfig's matcher and the filter's scope check.
                .route("transaction-void", r -> r
                        .path("/api/v1/transactions/{id}/void")
                        .and().method(HttpMethod.POST)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("transaction-service-cb")
                                        .setFallbackUri("forward:/fallback/transaction"))
                                .filter(grpcFilter.apply(config -> config.setOperation("VOID"))))
                        .uri("http://localhost"))

                .route("transaction-refund", r -> r
                        .path("/api/v1/transactions/{id}/refund")
                        .and().method(HttpMethod.POST)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("transaction-service-cb")
                                        .setFallbackUri("forward:/fallback/transaction"))
                                .filter(grpcFilter.apply(config -> config.setOperation("REFUND"))))
                        .uri("http://localhost"))

                // ── Admin dashboard (GET) ─────────────────────────────────────────────
                // ADMIN only: SecurityConfig's dedicated matcher. /api/v1/reports/x -> /internal/reporting/x.
                .route("reporting-dashboard", r -> r
                        .path("/api/v1/reports/dashboard")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .rewritePath("/api/v1/reports/(?<segment>.*)", "/internal/reporting/${segment}")
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("reporting-service-cb")
                                        .setFallbackUri("forward:/fallback/reporting")))
                        .uri(reportingServiceUrl))

                // ── Reporting: transaction history ────────────────────────────────────
                .route("reporting-transactions", r -> r
                        .path("/api/v1/reporting/transactions")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .rewritePath("/api/v1/reporting/(?<segment>.*)", "/internal/reporting/${segment}")
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("reporting-service-cb")
                                        .setFallbackUri("forward:/fallback/reporting")))
                        .uri(reportingServiceUrl))

                // ── Reporting: merchant summary ───────────────────────────────────────
                .route("reporting-merchant-summary", r -> r
                        .path("/api/v1/reporting/merchants/{merchantId}/summary")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .rewritePath("/api/v1/reporting/(?<segment>.*)", "/internal/reporting/${segment}")
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("reporting-service-cb")
                                        .setFallbackUri("forward:/fallback/reporting")))
                        .uri(reportingServiceUrl))

                // ── Reporting: all merchants summary ──────────────────────────────────
                .route("reporting-all-merchants", r -> r
                        .path("/api/v1/reporting/merchants/summary")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .rewritePath("/api/v1/reporting/(?<segment>.*)", "/internal/reporting/${segment}")
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("reporting-service-cb")
                                        .setFallbackUri("forward:/fallback/reporting")))
                        .uri(reportingServiceUrl))

                // ── Reporting: settlement batch ───────────────────────────────────────
                .route("reporting-settlement-batch", r -> r
                        .path("/api/v1/reporting/settlements/{batchId}")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .rewritePath("/api/v1/reporting/(?<segment>.*)", "/internal/reporting/${segment}")
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("reporting-service-cb")
                                        .setFallbackUri("forward:/fallback/reporting")))
                        .uri(reportingServiceUrl))

                // ── Reporting: merchant settlement ────────────────────────────────────
                .route("reporting-merchant-settlement", r -> r
                        .path("/api/v1/reporting/settlements/{batchId}/merchants/{merchantId}")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .rewritePath("/api/v1/reporting/(?<segment>.*)", "/internal/reporting/${segment}")
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("reporting-service-cb")
                                        .setFallbackUri("forward:/fallback/reporting")))
                        .uri(reportingServiceUrl))

                // ── Booking: room search ──────────────────────────────────────────────
                // Direct REST proxy — booking-service already speaks plain REST, so
                // (unlike the transaction routes) no rewritePath or gRPC bridge filter
                // is needed here.
                .route("room-search", r -> r
                        .path("/api/v1/rooms")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-service-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Booking: submit (POST) ────────────────────────────────────────────
                // Its own breaker id, "booking-submit-cb", distinct from room-search/
                // booking-get's "booking-service-cb": this route's backend latency
                // includes booking-service's own 5s gRPC deadline to transaction-service
                // (BookingService#initiatePayment), so its circuit-breaker/time-limiter
                // timeout must exceed 5s — set to 10s in CircuitBreakerConfig — without
                // loosening the other two (unaffected) booking routes' timeout.
                .route("booking-submit", r -> r
                        .path("/api/v1/bookings")
                        .and().method(HttpMethod.POST)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-submit-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Booking: get by id (GET) ──────────────────────────────────────────
                .route("booking-get", r -> r
                        .path("/api/v1/bookings/{id}")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-service-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Booking: check-in (POST) — layer 2b ───────────────────────────────
                // Falls through to SecurityConfig's existing broad FRONT_DESK/ADMIN
                // rule for /api/v1/bookings/** — no new matcher needed.
                .route("booking-check-in", r -> r
                        .path("/api/v1/bookings/{id}/check-in")
                        .and().method(HttpMethod.POST)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-service-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Booking: check-out (POST) — layer 2b ──────────────────────────────
                // Falls through to the existing broad FRONT_DESK/ADMIN rule, same as
                // check-in — no new matcher needed.
                // Its own breaker id, "booking-checkout-cb", so only this route gets the longer
                // time limit (gateway.circuit-breaker.checkout-timeout, 15 s): the charge can take
                // up to three 5 s tries inside booking-service, and at the old 5 s the gateway gave
                // up with a generic 503 while the checkout was still going to succeed.
                .route("booking-check-out", r -> r
                        .path("/api/v1/bookings/{id}/check-out")
                        .and().method(HttpMethod.POST)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-checkout-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Booking: charges (POST) — layer 2c ────────────────────────────────
                // Falls under SecurityConfig's existing broad FRONT_DESK/ADMIN rule for
                // /api/v1/bookings/** — no new matcher needed (contracts/api.md).
                .route("booking-charges-post", r -> r
                        .path("/api/v1/bookings/{id}/charges")
                        .and().method(HttpMethod.POST)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-service-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Booking: charges (GET) — layer 2c ─────────────────────────────────
                // Front-desk OR housekeeping (FR-003) — matched before the broad rule by
                // SecurityConfig's own dedicated matcher, same pattern as room-board.
                .route("booking-charges-get", r -> r
                        .path("/api/v1/bookings/{id}/charges")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-service-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Booking: checkout bill (GET) ──────────────────────────────────────
                // Falls through to SecurityConfig's broad FRONT_DESK/ADMIN rule for
                // /api/v1/bookings/** (housekeeping does not see the bill). Each booking
                // path needs its own route, or the gateway answers 404.
                .route("booking-bill-get", r -> r
                        .path("/api/v1/bookings/{id}/bill")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-service-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Room board (GET) — layer 2b ───────────────────────────────────────
                // /api/v1/rooms/board is a distinct literal path from room-search's
                // /api/v1/rooms, so there's no route-matching ambiguity regardless of
                // registration order.
                .route("room-board", r -> r
                        .path("/api/v1/rooms/board")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-service-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Room status update (PATCH) — layer 2b ─────────────────────────────
                // Falls under SecurityConfig's dedicated FRONT_DESK/HOUSEKEEPING/ADMIN
                // matcher for this exact path+method, same pattern as room-board.
                .route("room-status-update", r -> r
                        .path("/api/v1/rooms/{id}/status")
                        .and().method(HttpMethod.PATCH)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(rateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-service-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Guest front office: availability (GET, no JWT) — layer 2d ─────────
                // SecurityConfig permits this exact path without a token. It is keyed by
                // client IP (no JWT) and uses the stricter public limiter. booking-service
                // enforces the stay and date rules and prices every room itself.
                .route("public-availability", r -> r
                        .path("/api/v1/public/availability")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(publicRateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-service-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Guest front office: price estimate (GET, no JWT) ───────────────────
                // SecurityConfig permits this exact path without a token. Same public limiter and
                // breaker as availability; booking-service works the estimate out with the checkout
                // bill's own calculation.
                .route("public-estimate", r -> r
                        .path("/api/v1/public/estimate")
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(publicRateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-service-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                // ── Guest front office: create booking (POST, no JWT) — layer 2d ──────
                // Same breaker as the staff booking submit (its backend latency includes
                // the 5 s gRPC deadline, so it gets the longer timeout), and the same
                // public limiter as availability.
                .route("public-booking", r -> r
                        .path("/api/v1/public/bookings")
                        .and().method(HttpMethod.POST)
                        .filters(f -> f
                                .requestRateLimiter(c -> c
                                        .setRateLimiter(publicRateLimiter)
                                        .setKeyResolver(keyResolver))
                                .circuitBreaker(c -> c
                                        .setName("booking-submit-cb")
                                        .setFallbackUri("forward:/fallback/booking")))
                        .uri(bookingServiceUrl))

                .build();
    }
}
