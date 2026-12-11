package com.ecommerce.order.exception;

/**
 * Thrown when an order operation violates the allowed lifecycle state machine
 * or conflicts with an already processed idempotency key.
 */
public class OrderStateException extends RuntimeException {

    private final String errorCode;

    public OrderStateException(String message) {
        this(message, "INVALID_ORDER_STATE");
    }

    public OrderStateException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
