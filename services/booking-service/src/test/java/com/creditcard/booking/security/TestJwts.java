package com.creditcard.booking.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.util.Date;
import java.util.List;

/** Mints RS256 tokens like the dev auth mock does, and a decoder that trusts only the "real" test key. */
public final class TestJwts {

    public static final String ISSUER = "http://auth-service:9000";

    private static final KeyPair TRUSTED = newKeyPair();
    private static final KeyPair ATTACKER = newKeyPair();

    private TestJwts() {
    }

    /** Same validation as production (signature, expiry, issuer), against the trusted test key instead of a JWKS URL. */
    public static JwtDecoder decoder() {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) TRUSTED.getPublic()).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        return decoder;
    }

    /** A valid token for {@code role} (e.g. FRONT_DESK), signed by the trusted key. */
    public static String token(String role) {
        return sign(TRUSTED, ISSUER, role, 3600);
    }

    /** Claims a trusted role but is signed by a different key: a forgery. */
    public static String forged(String role) {
        return sign(ATTACKER, ISSUER, role, 3600);
    }

    public static String expired(String role) {
        return sign(TRUSTED, ISSUER, role, -3600);
    }

    public static String wrongIssuer(String role) {
        return sign(TRUSTED, "http://evil.example", role, 3600);
    }

    private static String sign(KeyPair key, String issuer, String role, long ttlSeconds) {
        try {
            long now = System.currentTimeMillis();
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject("test-" + role.toLowerCase())
                    .issuer(issuer)
                    .issueTime(new Date(now - 7_200_000))
                    .expirationTime(new Date(now + ttlSeconds * 1000))
                    .claim("authorities", List.of("ROLE_" + role))
                    .build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
            jwt.sign(new RSASSASigner(key.getPrivate()));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyPair newKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
