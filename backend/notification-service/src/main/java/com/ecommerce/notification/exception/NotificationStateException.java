package com.ecommerce.notification.exception;

/**
 * Thrown when a delivery retry conflicts with current notification state
 * (e.g., already delivered or maximum retry attempts exceeded).
 */
public class NotificationStateException extends RuntimeException {

    private final String errorCode;

    public NotificationStateException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
