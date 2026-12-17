package com.creditcard.booking.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * booking-service verifies the staff JWT itself instead of trusting an {@code X-User-Role} header, so a caller
 * that reaches this service directly (bypassing api-gateway) cannot pick its own role.
 * No token or a bad token on a staff route is 401; a valid token with the wrong role is 403.
 * The route-to-role rules mirror api-gateway's SecurityConfig.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private static final String[] FRONT_DESK_OR_ADMIN = {"FRONT_DESK", "ADMIN"};
    private static final String[] ANY_STAFF = {"FRONT_DESK", "HOUSEKEEPING", "ADMIN"};

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
            @Value("${springdoc.api-docs.enabled:false}") boolean docsEnabled) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    // API docs: open only when enabled (dev profile); otherwise the paths fall to "authenticated".
                    if (docsEnabled) {
                        auth.requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll();
                    }
                    auth
                            .requestMatchers("/actuator/**").permitAll()
                            // Guest front office: exactly these three routes (api-gateway exposes the same three).
                            .requestMatchers(HttpMethod.GET, "/api/v1/public/availability").permitAll()
                            .requestMatchers(HttpMethod.GET, "/api/v1/public/estimate").permitAll()
                            .requestMatchers(HttpMethod.POST, "/api/v1/public/bookings").permitAll()
                            // Room board: front desk, housekeeping, admin. Listed before the broad rule (first match wins).
                            .requestMatchers(HttpMethod.GET, "/api/v1/rooms/board").hasAnyRole(ANY_STAFF)
                            // Room status update: housekeeping and admin only.
                            .requestMatchers(HttpMethod.PATCH, "/api/v1/rooms/*/status").hasAnyRole("HOUSEKEEPING", "ADMIN")
                            // Booking detail and charges list: housekeeping may read them too.
                            .requestMatchers(HttpMethod.GET, "/api/v1/bookings/*").hasAnyRole(ANY_STAFF)
                            .requestMatchers(HttpMethod.GET, "/api/v1/bookings/*/charges").hasAnyRole(ANY_STAFF)
                            // Everything else on bookings and rooms: front desk and admin.
                            .requestMatchers("/api/v1/bookings/**", "/api/v1/rooms/**").hasAnyRole(FRONT_DESK_OR_ADMIN)
                            .anyRequest().authenticated();
                })
                // A bearer token that is present but bad is 401 even on a public route (same as the gateway).
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter())))
                .build();
    }

    /** Reads roles from the token's {@code authorities} claim (e.g. {@code ROLE_FRONT_DESK}), as api-gateway does. */
    static Converter<Jwt, AbstractAuthenticationToken> jwtConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("authorities");
        authorities.setAuthorityPrefix("");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }
}
