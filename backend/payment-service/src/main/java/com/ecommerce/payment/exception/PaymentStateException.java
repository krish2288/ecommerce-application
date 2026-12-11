package com.ecommerce.payment.exception;

/**
 * Thrown when a payment or refund operation conflicts with the current lifecycle state
 * (e.g., order already paid, inventory incomplete, idempotency conflict, or over-refund).
 */
public class PaymentStateException extends RuntimeException {

    private final String errorCode;

    public PaymentStateException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
