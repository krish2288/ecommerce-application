package com.ecommerce.payment.exception;

/**
 * Thrown when client input fails business validation rules such as unsupported currency,
 * invalid payment method, or amount mismatch against the authoritative order total.
 */
public class InvalidRequestException extends RuntimeException {

    private final String errorCode;

    public InvalidRequestException(String message) {
        this(message, "INVALID_REQUEST");
    }

    public InvalidRequestException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
