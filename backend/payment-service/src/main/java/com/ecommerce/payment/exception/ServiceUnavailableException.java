package com.ecommerce.payment.exception;

/**
 * Thrown when a required downstream dependency (Order Service, payment gateway, or Kafka broker)
 * is disabled, unreachable, or returns an unexpected response.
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
