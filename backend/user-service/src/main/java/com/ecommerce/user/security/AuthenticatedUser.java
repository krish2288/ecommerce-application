package com.ecommerce.user.security;

/**
 * Immutable authenticated user principal derived exclusively from a verified JWT.
 * Replaces untrusted client-supplied identity headers.
 */
public final class AuthenticatedUser {

    private final Long userId;
    private final String email;
    private final String role;

    public AuthenticatedUser(Long userId, String email, String role) {
        this.userId = userId;
        this.email = email;
        this.role = role;
    }

    public Long getUserId() {
        return userId;
    }

    public String getEmail() {
        return email;
    }

    public String getRole() {
        return role;
    }
}
