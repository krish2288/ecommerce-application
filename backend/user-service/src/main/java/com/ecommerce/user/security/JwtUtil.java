package com.ecommerce.user.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.util.Date;

/**
 * Issues and validates HMAC-SHA JWT access tokens for User Service.
 * Decodes the Base64 secret and builds the parser once at startup so invalid
 * or weak secret configurations fail fast before serving traffic.
 */
@Component
public class JwtUtil {

    private static final int MIN_SECRET_BYTES = 32;

    private final SecretKey signingKey;
    private final JwtParser jwtParser;
    private final long jwtExpirationMs;

    public JwtUtil(
            @Value("${jwt.secret}") String jwtSecret,
            @Value("${jwt.expiration}") long jwtExpirationMs) {
        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw new IllegalStateException("JWT secret must be configured via JWT_SECRET");
        }
        byte[] keyBytes = Decoders.BASE64.decode(jwtSecret.trim());
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT secret must decode to at least 256 bits (32 bytes)");
        }
        this.signingKey = Keys.hmacShaKeyFor(keyBytes);
        this.jwtParser = Jwts.parser().verifyWith(this.signingKey).build();
        this.jwtExpirationMs = jwtExpirationMs;
    }

    /**
     * Generates a signed JWT containing the user ID as subject along with email and role claims.
     */
    public String generateToken(Long userId, String email, String role) {
        long nowMillis = System.currentTimeMillis();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("email", email)
                .claim("role", role)
                .issuedAt(new Date(nowMillis))
                .expiration(new Date(nowMillis + jwtExpirationMs))
                .signWith(signingKey)
                .compact();
    }

    /**
     * Validates token signature, structure, and expiration timestamp.
     */
    public boolean validateToken(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        try {
            jwtParser.parseSignedClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Parses verified JWT claims in a single pass and constructs the authenticated principal.
     *
     * @throws JwtException if the token signature is invalid, malformed, or expired
     * @throws IllegalArgumentException if required subject or claims are missing or invalid
     */
    public AuthenticatedUser parseAuthenticatedUser(String token) {
        Claims claims = parseToken(token);
        String subject = claims.getSubject();
        String email = claims.get("email", String.class);
        String role = claims.get("role", String.class);
        if (subject == null || email == null || role == null) {
            throw new IllegalArgumentException("JWT is missing required identity claims");
        }
        return new AuthenticatedUser(Long.parseLong(subject), email, role);
    }

    public Claims parseToken(String token) {
        return jwtParser.parseSignedClaims(token).getPayload();
    }

    public String extractUserId(String token) {
        return parseToken(token).getSubject();
    }

    public String extractEmail(String token) {
        return parseToken(token).get("email", String.class);
    }

    public String extractRole(String token) {
        return parseToken(token).get("role", String.class);
    }
}
