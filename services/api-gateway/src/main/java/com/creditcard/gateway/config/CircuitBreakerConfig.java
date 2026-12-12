package com.creditcard.gateway.config;

import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.circuitbreaker.resilience4j.ReactiveResilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
public class CircuitBreakerConfig {

    /**
     * booking-submit's backend call (BookingService#initiatePayment) carries its own
     * 5s gRPC deadline to transaction-service — the gateway's timeout for that one
     * route must exceed it, or the gateway gives up and serves a 503 fallback before
     * the backend's own deadline logic ever gets to run. {@link
     * ReactiveResilience4JCircuitBreakerFactory} has no per-id override on top of
     * {@code configureDefault} (that exists only on the non-reactive factory) — the
     * `id` argument into this function IS the per-route mechanism, so branching on it
     * here is how every other route keeps its unaffected default.
     */
    private static final String BOOKING_SUBMIT_CB = "booking-submit-cb";
    /** The check-out route's own breaker id (see RouteConfig). Only this id gets the checkout timeout below. */
    private static final String BOOKING_CHECKOUT_CB = "booking-checkout-cb";
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration BOOKING_SUBMIT_TIMEOUT = Duration.ofSeconds(10);

    /**
     * How long the gateway waits for the check-out route. It comes from configuration
     * ({@code gateway.circuit-breaker.checkout-timeout}, env GATEWAY_CHECKOUT_TIMEOUT), not from code. booking-service
     * tries the charge up to three times with a 5 s deadline each, so this must be longer than one try. The initializer
     * is the same value as the setting's default, so a hand-built instance (tests) behaves like the running app.
     */
    @Value("${gateway.circuit-breaker.checkout-timeout:15s}")
    private Duration checkoutTimeout = Duration.ofSeconds(15);

    @Bean
    public Customizer<ReactiveResilience4JCircuitBreakerFactory> defaultCircuitBreakerCustomizer() {
        return factory -> factory.configureDefault(id -> new Resilience4JConfigBuilder(id)
                .timeLimiterConfig(TimeLimiterConfig.custom()
                        .timeoutDuration(timeoutFor(id))
                        .build())
                .circuitBreakerConfig(
                        io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.ofDefaults())
                .build());
    }

    Duration timeoutFor(String id) {
        if (BOOKING_CHECKOUT_CB.equals(id)) {
            return checkoutTimeout;
        }
        return BOOKING_SUBMIT_CB.equals(id) ? BOOKING_SUBMIT_TIMEOUT : DEFAULT_TIMEOUT;
    }
}
