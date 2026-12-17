package com.creditcard.gateway.config;

import com.creditcard.gateway.exception.GatewayAuthExceptionHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import reactor.core.publisher.Flux;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    private final GatewayAuthExceptionHandler authExceptionHandler;

    private final ServerWebExchangeMatcher docsMatcher;

    public SecurityConfig(GatewayAuthExceptionHandler authExceptionHandler,
                          @Value("${springdoc.api-docs.enabled:false}") boolean docsEnabled) {
        this.authExceptionHandler = authExceptionHandler;
        this.docsMatcher = docsMatcher(docsEnabled);
    }

    /**
     * Swagger UI and the OpenAPI spec need no token, but only when the docs are enabled
     * (local/dev profiles). Disabled, this matches nothing, so the paths stay protected.
     */
    static ServerWebExchangeMatcher docsMatcher(boolean enabled) {
        return enabled
                ? ServerWebExchangeMatchers.pathMatchers("/swagger-ui.html", "/swagger-ui/**",
                        "/webjars/swagger-ui/**", "/v3/api-docs/**")
                : exchange -> ServerWebExchangeMatcher.MatchResult.notMatch();
    }

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .authorizeExchange(auth -> auth
                        // API docs (local/dev only; see docsMatcher)
                        .matchers(docsMatcher).permitAll()
                        // Public endpoints
                        .pathMatchers("/actuator/**").permitAll()
                        .pathMatchers("/fallback/**").permitAll()
                        // Guest front office (layer 2d): exactly these three routes need no JWT.
                        // Exact paths, not /api/v1/public/**, so nothing else under the prefix opens.
                        .pathMatchers(HttpMethod.GET, "/api/v1/public/availability").permitAll()
                        .pathMatchers(HttpMethod.GET, "/api/v1/public/estimate").permitAll()
                        .pathMatchers(HttpMethod.POST, "/api/v1/public/bookings").permitAll()
                        // Transaction routes
                        .pathMatchers(HttpMethod.POST, "/api/v1/transactions")
                                .hasAnyRole("MERCHANT", "ADMIN")
                        // Void and refund: the paying side only (a merchant on its own payments, or an admin)
                        .pathMatchers(HttpMethod.POST, "/api/v1/transactions/*/void", "/api/v1/transactions/*/refund")
                                .hasAnyRole("MERCHANT", "ADMIN")
                        .pathMatchers(HttpMethod.GET, "/api/v1/transactions/**")
                                .authenticated()
                        // Admin dashboard — ADMIN only (front desk, housekeeping, support, merchants get 403)
                        .pathMatchers(HttpMethod.GET, "/api/v1/reports/dashboard")
                                .hasRole("ADMIN")
                        // Reporting — admin/support only for sensitive routes
                        .pathMatchers(HttpMethod.GET, "/api/v1/reporting/merchants/summary")
                                .hasAnyRole("ADMIN", "SUPPORT")
                        .pathMatchers(HttpMethod.GET, "/api/v1/reporting/settlements/**")
                                .hasAnyRole("ADMIN", "SUPPORT")
                        // Reporting — all authenticated roles for per-merchant and transactions
                        .pathMatchers(HttpMethod.GET, "/api/v1/reporting/**")
                                .authenticated()
                        // Room board (layer 2b) — front-desk OR housekeeping. Matched
                        // before the broader booking/room rule below (Spring evaluates
                        // authorizeExchange matchers in order; first match governs), so
                        // this one specific route gets HOUSEKEEPING without granting it
                        // to check-in/check-out/room-search/booking-get too.
                        .pathMatchers(HttpMethod.GET, "/api/v1/rooms/board")
                                .hasAnyRole("FRONT_DESK", "HOUSEKEEPING", "ADMIN")
                        // Room status update — housekeeping and admin only. Front desk can see
                        // the board but not change a room's status (enforced here, not just in the
                        // UI). Matched before the broad rule below for the same reason as the board.
                        .pathMatchers(HttpMethod.PATCH, "/api/v1/rooms/*/status")
                                .hasAnyRole("HOUSEKEEPING", "ADMIN")
                        // Booking detail and charges (layer 2c) — front-desk OR
                        // housekeeping (contracts/api.md FR-003/FR-014): housekeeping
                        // needs the balance/charges alongside the booking detail from the
                        // same screen as the board. Matched before the broad rule below
                        // for the same reason as room-board/room-status-update.
                        .pathMatchers(HttpMethod.GET, "/api/v1/bookings/*")
                                .hasAnyRole("FRONT_DESK", "HOUSEKEEPING", "ADMIN")
                        .pathMatchers(HttpMethod.GET, "/api/v1/bookings/*/charges")
                                .hasAnyRole("FRONT_DESK", "HOUSEKEEPING", "ADMIN")
                        // Booking — B2B, staff-only (FR-017): front-desk staff create and
                        // manage bookings on a guest's behalf; guests never call this API.
                        .pathMatchers("/api/v1/bookings/**", "/api/v1/rooms/**")
                                .hasAnyRole("FRONT_DESK", "ADMIN")
                        .anyExchange().authenticated()
                )
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(authExceptionHandler)
                        .accessDeniedHandler(authExceptionHandler)
                )
                .build();
    }

    @Bean
    public ReactiveJwtAuthenticationConverter jwtAuthenticationConverter() {
        ReactiveJwtAuthenticationConverter converter = new ReactiveJwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<String> authorities = extractAuthorities(jwt);
            List<SimpleGrantedAuthority> grantedAuthorities = authorities.stream()
                    .map(SimpleGrantedAuthority::new)
                    .collect(Collectors.toList());
            return Flux.fromIterable(grantedAuthorities);
        });
        return converter;
    }

    @SuppressWarnings("unchecked")
    private Collection<String> extractAuthorities(Jwt jwt) {
        Object authoritiesClaim = jwt.getClaim("authorities");
        if (authoritiesClaim instanceof Collection) {
            return (Collection<String>) authoritiesClaim;
        }
        // Fallback: check scope claim
        String scope = jwt.getClaimAsString("scope");
        if (scope != null && !scope.isBlank()) {
            return List.of("ROLE_" + scope.toUpperCase());
        }
        return Collections.emptyList();
    }
}
