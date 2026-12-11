package com.ecommerce.payment.exception;

/**
 * Preserved domain exception for explicit payment failure conditions.
 */
public class PaymentFailedException extends RuntimeException {

    private final String errorCode;

    public PaymentFailedException(String message) {
        this(message, "PAYMENT_FAILED");
    }

    public PaymentFailedException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
