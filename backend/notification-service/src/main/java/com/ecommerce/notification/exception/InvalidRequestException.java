package com.ecommerce.notification.exception;

/**
 * Thrown when query parameters, filters, or simulation overrides violate API rules.
 */
public class InvalidRequestException extends RuntimeException {

    private final String errorCode;

    public InvalidRequestException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
