package com.ecommerce.order.exception;

/**
 * Thrown when an upstream dependency (Catalog Service, Inventory Service, or Kafka broker)
 * cannot complete a required synchronous operation within configured limits.
 */
public class ServiceUnavailableException extends RuntimeException {

    private final String errorCode;

    public ServiceUnavailableException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public ServiceUnavailableException(String message, String errorCode, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
