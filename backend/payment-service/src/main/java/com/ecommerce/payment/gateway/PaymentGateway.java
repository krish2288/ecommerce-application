package com.ecommerce.payment.gateway;

import com.ecommerce.payment.entity.Payment;

import java.math.BigDecimal;

/**
 * Abstraction for payment provider execution so local simulated behavior can be replaced
 * by a verified production provider without changing core payment lifecycle logic.
 */
public interface PaymentGateway {

    GatewayResponse charge(ChargeCommand command);

    GatewayResponse refund(RefundCommand command);

    boolean isSimulated();

    String getProviderName();

    enum GatewayStatus {
        SUCCEEDED, FAILED, UNKNOWN
    }

    record ChargeCommand(
            Long orderId,
            Long customerId,
            String transactionReference,
            BigDecimal amount,
            String currency,
            Payment.PaymentMethod paymentMethod,
            String requestedOutcome) {}

    record RefundCommand(
            Long orderId,
            String refundReference,
            String originalGatewayTransactionId,
            BigDecimal amount,
            String currency,
            String reason,
            String requestedOutcome) {}

    record GatewayResponse(
            GatewayStatus status,
            String gatewayReferenceId,
            String failureReason,
            boolean simulated,
            String providerName) {}
}
