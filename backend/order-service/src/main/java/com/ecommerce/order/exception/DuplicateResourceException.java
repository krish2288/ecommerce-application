package com.ecommerce.order.exception;

/**
 * Thrown when a uniqueness or idempotency constraint conflicts with an existing resource.
 */
public class DuplicateResourceException extends RuntimeException {

    private final String errorCode;

    public DuplicateResourceException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
