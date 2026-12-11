package com.ecommerce.gateway.security;

import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;

import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtUtilTest {

    private static final String TEST_SECRET =
            "dGhpcy1pcy1hLXRlc3QtMjU2LWJpdC1zZWNyZXQta2V5LWZvci1qd3QtdGVzdGluZy0xMjM0NTY=";

    @Test
    void constructor_rejectsBlankOrWeakSecrets() {
        assertThatThrownBy(() -> new JwtUtil(""))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JwtUtil("c2hvcnQ="))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("256 bits");
    }

    @Test
    void parseAuthenticatedUser_validatesClaimsSignatureExpirationAndSupportedRoles() {
        JwtUtil jwtUtil = new JwtUtil(TEST_SECRET);

        String validCustomer = signToken("10", "cust@example.com", "CUSTOMER", 300_000L, TEST_SECRET);
        AuthenticatedUser user = jwtUtil.parseAuthenticatedUser(validCustomer);
        assertThat(user.getUserId()).isEqualTo(10L);
        assertThat(user.getEmail()).isEqualTo("cust@example.com");
        assertThat(user.getRole()).isEqualTo("CUSTOMER");

        String expired = signToken("10", "cust@example.com", "CUSTOMER", -10_000L, TEST_SECRET);
        assertThatThrownBy(() -> jwtUtil.parseAuthenticatedUser(expired))
                .isInstanceOf(JwtException.class);

        String differentKey = "YW5vdGhlci10ZXN0LTI1Ni1iaXQtc2VjcmV0LWtleS1mb3Itc2lnbmluZy10b2tlbnMtOTg3";
        String tampered = signToken("10", "cust@example.com", "ADMIN", 300_000L, differentKey);
        assertThatThrownBy(() -> jwtUtil.parseAuthenticatedUser(tampered))
                .isInstanceOf(JwtException.class);

        String unsupportedRole = signToken("10", "cust@example.com", "SUPERUSER", 300_000L, TEST_SECRET);
        assertThatThrownBy(() -> jwtUtil.parseAuthenticatedUser(unsupportedRole))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported JWT role");
    }

    private String signToken(String subject, String email, String role, long ttlMillis, String secretBase64) {
        long now = System.currentTimeMillis();
        return Jwts.builder()
                .subject(subject)
                .claim("email", email)
                .claim("role", role)
                .issuedAt(new Date(now))
                .expiration(new Date(now + ttlMillis))
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(secretBase64)))
                .compact();
    }
}

