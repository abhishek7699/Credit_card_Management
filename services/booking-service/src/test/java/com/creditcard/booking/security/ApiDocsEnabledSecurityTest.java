package com.creditcard.booking.security;

import com.creditcard.booking.controller.RoomController;
import com.creditcard.booking.service.RoomAvailabilityService;
import com.creditcard.booking.service.RoomService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** With the dev profile's springdoc switch on, the docs paths need no token (and nothing else opens up). */
@WebMvcTest(RoomController.class)
@Import({SecurityConfig.class, ApiDocsEnabledSecurityTest.RealDecoder.class})
@TestPropertySource(properties = "springdoc.api-docs.enabled=true")
class ApiDocsEnabledSecurityTest {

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
    private RoomService roomService;
    @MockBean
    private RoomAvailabilityService roomAvailabilityService;

    @Test
    void docsPaths_areNotBlockedBySecurity() throws Exception {
        // No docs controller in this slice, so an open path is a 404 rather than a 401.
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isNotFound());
    }

    @Test
    void staffRoutes_stillNeedAToken() throws Exception {
        mockMvc.perform(get("/api/v1/rooms/board")).andExpect(status().isUnauthorized());
    }

    @Test
    void productionDecoder_isBuiltFromJwksUriAndIssuer() {
        assertNotNull(new JwtDecoderConfig().jwtDecoder("http://auth-service:9000/.well-known/jwks.json",
                "http://auth-service:9000"));
    }
}
