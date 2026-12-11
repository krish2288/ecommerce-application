package com.ecommerce.notification.delivery;

import com.ecommerce.notification.entity.Notification;
import org.springframework.stereotype.Component;

/**
 * In-app inbox delivery channel backed directly by the persisted {@link Notification} record.
 */
@Component
public class InAppNotificationDelivery implements NotificationDelivery {

    @Override
    public boolean supports(Notification.NotificationChannel channel) {
        return channel == Notification.NotificationChannel.IN_APP;
    }

    @Override
    public boolean isSimulated() {
        return false;
    }

    @Override
    public DeliveryResult deliver(Notification notification, String requestedOutcome) {
        return new DeliveryResult(true, "IN_APP_INBOX", false, null);
    }
}
