package com.ecommerce.payment.gateway;

import com.ecommerce.payment.exception.InvalidRequestException;
import com.ecommerce.payment.exception.ServiceUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.UUID;

/**
 * Deterministic local-development payment gateway simulator.
 *
 * <p>Does not process real money, collect payment card numbers, or contact external providers.
 * Must be disabled via {@code payment.gateway.simulated.enabled=false} outside development/test
 * environments unless replaced with an actual payment provider implementation.</p>
 */
@Component
public class SimulatedPaymentGateway implements PaymentGateway {

    private static final String PROVIDER_NAME = "SIMULATED_GATEWAY";

    private final boolean enabled;
    private final GatewayStatus defaultOutcome;

    public SimulatedPaymentGateway(
            @Value("${payment.gateway.simulated.enabled:true}") boolean enabled,
            @Value("${payment.gateway.simulated.default-outcome:SUCCEEDED}") String defaultOutcome) {
        this.enabled = enabled;
        this.defaultOutcome = parseConfiguredOutcome(defaultOutcome);
    }

    @Override
    public GatewayResponse charge(ChargeCommand command) {
        ensureEnabled();
        GatewayStatus resolved = resolveOutcome(command.requestedOutcome(), true);
        String gatewayTxId = "SIM-GW-" + UUID.randomUUID().toString().substring(0, 12).toUpperCase(Locale.ROOT);
        return switch (resolved) {
            case SUCCEEDED -> new GatewayResponse(GatewayStatus.SUCCEEDED, gatewayTxId, null, true, PROVIDER_NAME);
            case FAILED -> new GatewayResponse(
                    GatewayStatus.FAILED, gatewayTxId, "Simulated gateway declined the payment", true, PROVIDER_NAME);
            case UNKNOWN -> new GatewayResponse(
                    GatewayStatus.UNKNOWN, gatewayTxId,
                    "Simulated gateway timeout; outcome unknown pending reconciliation", true, PROVIDER_NAME);
        };
    }

    @Override
    public GatewayResponse refund(RefundCommand command) {
        ensureEnabled();
        GatewayStatus resolved = resolveOutcome(command.requestedOutcome(), false);
        String gatewayRefundId = "SIM-RFND-" + UUID.randomUUID().toString().substring(0, 12).toUpperCase(Locale.ROOT);
        if (resolved == GatewayStatus.SUCCEEDED) {
            return new GatewayResponse(GatewayStatus.SUCCEEDED, gatewayRefundId, null, true, PROVIDER_NAME);
        }
        return new GatewayResponse(
                GatewayStatus.FAILED, gatewayRefundId, "Simulated gateway rejected refund request", true, PROVIDER_NAME);
    }

    @Override
    public boolean isSimulated() {
        return true;
    }

    @Override
    public String getProviderName() {
        return PROVIDER_NAME;
    }

    private void ensureEnabled() {
        if (!enabled) {
            throw new ServiceUnavailableException(
                    "Simulated payment gateway is disabled and no live provider is configured",
                    "PAYMENT_GATEWAY_DISABLED");
        }
    }

    private GatewayStatus resolveOutcome(String requestedOutcome, boolean allowUnknown) {
        if (requestedOutcome == null || requestedOutcome.isBlank()) {
            return defaultOutcome;
        }
        String normalized = requestedOutcome.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "SUCCEED", "SUCCEEDED", "SUCCESS" -> GatewayStatus.SUCCEEDED;
            case "FAIL", "FAILED", "FAILURE" -> GatewayStatus.FAILED;
            case "TIMEOUT", "UNKNOWN" -> {
                if (!allowUnknown) {
                    throw new InvalidRequestException("TIMEOUT outcome is not supported for refunds", "INVALID_SIMULATION_OUTCOME");
                }
                yield GatewayStatus.UNKNOWN;
            }
            default -> throw new InvalidRequestException(
                    "Unsupported simulatedOutcome value: " + requestedOutcome,
                    "INVALID_SIMULATION_OUTCOME");
        };
    }

    private GatewayStatus parseConfiguredOutcome(String value) {
        if (value == null || value.isBlank()) {
            return GatewayStatus.SUCCEEDED;
        }
        return GatewayStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
    }
}
