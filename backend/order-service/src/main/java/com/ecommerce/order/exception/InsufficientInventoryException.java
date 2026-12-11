package com.ecommerce.order.exception;

/**
 * Thrown when pre-checkout or cart verification determines insufficient available inventory.
 */
public class InsufficientInventoryException extends RuntimeException {

    private final String errorCode;

    public InsufficientInventoryException(String message) {
        super(message);
        this.errorCode = "INSUFFICIENT_INVENTORY";
    }

    public String getErrorCode() {
        return errorCode;
    }
}
