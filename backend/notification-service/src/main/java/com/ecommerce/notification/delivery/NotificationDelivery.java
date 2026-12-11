package com.ecommerce.notification.delivery;

import com.ecommerce.notification.entity.Notification;

/**
 * Channel delivery abstraction separating persistence from simulated external transport.
 */
public interface NotificationDelivery {

    boolean supports(Notification.NotificationChannel channel);

    boolean isSimulated();

    DeliveryResult deliver(Notification notification, String requestedOutcome);

    record DeliveryResult(boolean sent, String providerName, boolean simulated, String failureReason) {}
}
