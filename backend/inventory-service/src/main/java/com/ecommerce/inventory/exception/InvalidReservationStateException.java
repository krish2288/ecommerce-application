package com.ecommerce.inventory.exception;

public class InvalidReservationStateException extends RuntimeException {

    private final String errorCode;

    public InvalidReservationStateException(String message) {
        this(message, "INVALID_RESERVATION_STATE");
    }

    public InvalidReservationStateException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
