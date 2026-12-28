package com.hearyou.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JwtTokenServiceTest {

    private final JwtTokenService jwtService = new JwtTokenService("test-jwt-secret-key-at-least-32-bytes-long");

    @Test
    void shouldSignAndVerifyValidToken() {
        String token = jwtService.generateToken(1001L, "USER", 3600);
        JwtTokenService.TokenClaims claims = jwtService.verifyAndParse(token);
        assertNotNull(claims);
        assertEquals(1001L, claims.userId());
        assertEquals("USER", claims.role());
    }

    @Test
    void shouldRejectTamperedOrExpiredToken() {
        String token = jwtService.generateToken(1001L, "USER", 3600);
        // Tamper signature
        String tampered = token.substring(0, token.length() - 3) + "xyz";
        assertNull(jwtService.verifyAndParse(tampered));

        // Expired token
        String expired = jwtService.generateToken(1001L, "USER", -10);
        assertNull(jwtService.verifyAndParse(expired));
    }
}
