package com.ecommerce.user.security;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("JwtUtil Unit Tests")
class JwtUtilTest {

    private static final String TEST_SECRET =
            "dGVzdC1zZWNyZXQta2V5LWZvci1qd3QtdG9rZW4tZ2VuZXJhdGlvbi11c2UtYS12ZXJ5LWxvbmctc2VjdXJlLXN0cmluZw==";

    private static final String OTHER_SECRET =
            "YW5vdGhlci1kaWZmZXJlbnQtc2VjcmV0LWtleS1mb3Itc2lnbmF0dXJlLW1pc21hdGNoLXRlc3RpbmctMTIzNDU2";

    @Test
    @DisplayName("Generate and parse token extracts verified identity claims")
    void generateAndParseToken_Success() {
        JwtUtil jwtUtil = new JwtUtil(TEST_SECRET, 60000L);
        String token = jwtUtil.generateToken(42L, "alice@example.com", "CUSTOMER");

        assertTrue(jwtUtil.validateToken(token));
        AuthenticatedUser principal = jwtUtil.parseAuthenticatedUser(token);
        assertEquals(42L, principal.getUserId());
        assertEquals("alice@example.com", principal.getEmail());
        assertEquals("CUSTOMER", principal.getRole());
    }

    @Test
    @DisplayName("Rejects token signed with a different secret key")
    void validateToken_InvalidSignature_Rejected() {
        JwtUtil signer = new JwtUtil(TEST_SECRET, 60000L);
        JwtUtil verifier = new JwtUtil(OTHER_SECRET, 60000L);

        String token = signer.generateToken(1L, "alice@example.com", "CUSTOMER");

        assertFalse(verifier.validateToken(token));
        assertThrows(JwtException.class, () -> verifier.parseAuthenticatedUser(token));
    }

    @Test
    @DisplayName("Rejects expired JWT tokens")
    void validateToken_ExpiredToken_Rejected() {
        JwtUtil jwtUtil = new JwtUtil(TEST_SECRET, -5000L);
        String expiredToken = jwtUtil.generateToken(1L, "alice@example.com", "CUSTOMER");

        assertFalse(jwtUtil.validateToken(expiredToken));
        assertThrows(ExpiredJwtException.class, () -> jwtUtil.parseAuthenticatedUser(expiredToken));
    }

    @Test
    @DisplayName("Rejects malformed and blank tokens")
    void validateToken_MalformedToken_Rejected() {
        JwtUtil jwtUtil = new JwtUtil(TEST_SECRET, 60000L);

        assertFalse(jwtUtil.validateToken("not.a.jwt"));
        assertFalse(jwtUtil.validateToken(""));
        assertFalse(jwtUtil.validateToken(null));
    }

    @Test
    @DisplayName("Fails fast when Base64 secret is shorter than 256 bits")
    void constructor_ShortSecret_ThrowsException() {
        String shortSecret = Base64.getEncoder().encodeToString("too-short".getBytes());

        assertThrows(IllegalStateException.class, () -> new JwtUtil(shortSecret, 60000L));
        assertThrows(IllegalStateException.class, () -> new JwtUtil("   ", 60000L));
    }
}
