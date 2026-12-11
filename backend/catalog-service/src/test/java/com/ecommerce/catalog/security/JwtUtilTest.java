package com.ecommerce.catalog.security;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import java.util.Base64;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Catalog JwtUtil Unit Tests")
class JwtUtilTest {

    private static final String TEST_SECRET =
            "dGVzdC1zZWNyZXQta2V5LWZvci1qd3QtdG9rZW4tZ2VuZXJhdGlvbi11c2UtYS12ZXJ5LWxvbmctc2VjdXJlLXN0cmluZw==";

    private static final String OTHER_SECRET =
            "YW5vdGhlci1kaWZmZXJlbnQtc2VjcmV0LWtleS1mb3Itc2lnbmF0dXJlLW1pc21hdGNoLXRlc3RpbmctMTIzNDU2";

    static String signTestToken(String secret, Long userId, String email, String role, long ttlMillis) {
        SecretKey key = Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret));
        long now = System.currentTimeMillis();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("email", email)
                .claim("role", role)
                .issuedAt(new Date(now))
                .expiration(new Date(now + ttlMillis))
                .signWith(key)
                .compact();
    }

    @Test
    @DisplayName("Parses valid JWT claims into AuthenticatedUser")
    void parseAuthenticatedUser_ValidToken() {
        JwtUtil jwtUtil = new JwtUtil(TEST_SECRET);
        String token = signTestToken(TEST_SECRET, 7L, "admin@example.com", "ADMIN", 60000L);

        AuthenticatedUser principal = jwtUtil.parseAuthenticatedUser(token);
        assertEquals(7L, principal.getUserId());
        assertEquals("admin@example.com", principal.getEmail());
        assertEquals("ADMIN", principal.getRole());
    }

    @Test
    @DisplayName("Rejects token signed with wrong secret key")
    void parseAuthenticatedUser_InvalidSignature_ThrowsJwtException() {
        JwtUtil verifier = new JwtUtil(TEST_SECRET);
        String forged = signTestToken(OTHER_SECRET, 7L, "admin@example.com", "ADMIN", 60000L);

        assertThrows(JwtException.class, () -> verifier.parseAuthenticatedUser(forged));
    }

    @Test
    @DisplayName("Rejects expired JWT token")
    void parseAuthenticatedUser_ExpiredToken_ThrowsExpiredJwtException() {
        JwtUtil verifier = new JwtUtil(TEST_SECRET);
        String expired = signTestToken(TEST_SECRET, 7L, "admin@example.com", "ADMIN", -5000L);

        assertThrows(ExpiredJwtException.class, () -> verifier.parseAuthenticatedUser(expired));
    }

    @Test
    @DisplayName("Fails fast when configured Base64 secret is too short")
    void constructor_ShortSecret_ThrowsIllegalState() {
        String shortSecret = Base64.getEncoder().encodeToString("short".getBytes());
        assertThrows(IllegalStateException.class, () -> new JwtUtil(shortSecret));
        assertThrows(IllegalStateException.class, () -> new JwtUtil(" "));
    }
}
