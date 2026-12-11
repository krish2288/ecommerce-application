package com.ecommerce.notification.delivery;

import com.ecommerce.notification.entity.Notification;
import com.ecommerce.notification.exception.InvalidRequestException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * Deterministic simulated external notification dispatcher for {@code EMAIL} and {@code SMS}.
 * Does not send real external emails, SMS messages, or require third-party provider credentials.
 */
@Component
public class SimulatedNotificationDelivery implements NotificationDelivery {

    private final boolean enabled;
    private final boolean defaultSent;

    public SimulatedNotificationDelivery(
            @Value("${notification.delivery.simulated.enabled:true}") boolean enabled,
            @Value("${notification.delivery.simulated.default-outcome:SENT}") String defaultOutcome) {
        this.enabled = enabled;
        this.defaultSent = parseOutcome(defaultOutcome);
    }

    @Override
    public boolean supports(Notification.NotificationChannel channel) {
        return channel == Notification.NotificationChannel.EMAIL
                || channel == Notification.NotificationChannel.SMS;
    }

    @Override
    public boolean isSimulated() {
        return true;
    }

    @Override
    public DeliveryResult deliver(Notification notification, String requestedOutcome) {
        String provider = "SIMULATED_" + notification.getChannel().name();
        if (!enabled) {
            return new DeliveryResult(false, provider, true,
                    "Simulated external notification delivery is disabled");
        }
        boolean shouldSend = (requestedOutcome != null && !requestedOutcome.isBlank())
                ? parseOutcome(requestedOutcome)
                : defaultSent;
        if (shouldSend) {
            return new DeliveryResult(true, provider, true, null);
        }
        return new DeliveryResult(false, provider, true,
                "Simulated external delivery failure for channel " + notification.getChannel().name());
    }

    private boolean parseOutcome(String rawOutcome) {
        String normalized = rawOutcome.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "SENT", "SUCCEED", "SUCCEEDED", "SUCCESS" -> true;
            case "FAILED", "FAIL", "FAILURE" -> false;
            default -> throw new InvalidRequestException(
                    "Unsupported simulated delivery outcome: " + rawOutcome,
                    "INVALID_DELIVERY_OUTCOME");
        };
    }
}
