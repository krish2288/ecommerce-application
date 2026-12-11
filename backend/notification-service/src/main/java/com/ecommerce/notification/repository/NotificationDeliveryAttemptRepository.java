package com.ecommerce.notification.repository;

import com.ecommerce.notification.entity.NotificationDeliveryAttempt;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

/**
 * Repository for notification delivery attempt history records.
 */
@Repository
public interface NotificationDeliveryAttemptRepository extends JpaRepository<NotificationDeliveryAttempt, Long> {

    List<NotificationDeliveryAttempt> findByNotificationIdOrderByAttemptNumberAsc(Long notificationId);

    List<NotificationDeliveryAttempt> findByNotificationIdInOrderByAttemptNumberAsc(Collection<Long> notificationIds);
}
