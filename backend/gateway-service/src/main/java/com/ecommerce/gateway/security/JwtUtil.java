package com.ecommerce.gateway.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.util.Set;

/**
 * Validates JWT access tokens using the shared HMAC-SHA signing key.
 * Caches the immutable {@link JwtParser} at startup rather than rebuilding keys per request.
 */
@Component
public class JwtUtil {

    private static final int MIN_SECRET_BYTES = 32;
    private static final Set<String> SUPPORTED_ROLES = Set.of("CUSTOMER", "ADMIN");

    private final JwtParser jwtParser;

    public JwtUtil(@Value("${jwt.secret}") String jwtSecret) {
        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw new IllegalStateException("JWT secret must be configured via JWT_SECRET");
        }
        byte[] keyBytes = Decoders.BASE64.decode(jwtSecret.trim());
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT secret must decode to at least 256 bits (32 bytes)");
        }
        SecretKey signingKey = Keys.hmacShaKeyFor(keyBytes);
        this.jwtParser = Jwts.parser().verifyWith(signingKey).build();
    }

    /**
     * Parses verified JWT claims and enforces required identity and role claims.
     *
     * @throws JwtException if the token signature is invalid, malformed, or expired
     * @throws IllegalArgumentException if required claims or supported roles are missing/invalid
     */
    public AuthenticatedUser parseAuthenticatedUser(String token) {
        Claims claims = jwtParser.parseSignedClaims(token).getPayload();
        String subject = claims.getSubject();
        String email = claims.get("email", String.class);
        String role = claims.get("role", String.class);
        if (subject == null || subject.isBlank() || email == null || email.isBlank() || role == null) {
            throw new IllegalArgumentException("JWT is missing required identity claims");
        }
        String normalizedRole = role.trim().toUpperCase();
        if (!SUPPORTED_ROLES.contains(normalizedRole)) {
            throw new IllegalArgumentException("Unsupported JWT role claim: " + role);
        }
        return new AuthenticatedUser(Long.parseLong(subject), email, normalizedRole);
    }
}

