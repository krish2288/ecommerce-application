package com.ecommerce.notification.repository;

import com.ecommerce.notification.entity.Notification;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Persistence gateway for customer notifications, including batch ownership-scoped updates
 * and pessimistic locking during delivery retries.
 */
@Repository
public interface NotificationRepository extends JpaRepository<Notification, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT n FROM Notification n WHERE n.id = :id")
    Optional<Notification> findByIdForUpdate(@Param("id") Long id);

    Optional<Notification> findByLogicalKeyAndChannel(String logicalKey, Notification.NotificationChannel channel);

    Page<Notification> findByCustomerIdOrderByCreatedAtDesc(Long customerId, Pageable pageable);

    Page<Notification> findByCustomerIdAndReadStatusOrderByCreatedAtDesc(
            Long customerId, boolean readStatus, Pageable pageable);

    Page<Notification> findByCustomerIdAndTypeOrderByCreatedAtDesc(
            Long customerId, Notification.NotificationType type, Pageable pageable);

    Page<Notification> findByCustomerIdAndTypeAndReadStatusOrderByCreatedAtDesc(
            Long customerId, Notification.NotificationType type, boolean readStatus, Pageable pageable);

    long countByCustomerIdAndReadStatus(Long customerId, boolean readStatus);

    @Modifying
    @Query("UPDATE Notification n SET n.readStatus = true, n.readAt = :readAt "
            + "WHERE n.customerId = :customerId AND n.readStatus = false")
    int markAllAsReadByCustomerId(@Param("customerId") Long customerId, @Param("readAt") LocalDateTime readAt);

    Page<Notification> findAllByOrderByCreatedAtDesc(Pageable pageable);

    Page<Notification> findByDeliveryStatusOrderByCreatedAtDesc(
            Notification.DeliveryStatus deliveryStatus, Pageable pageable);

    Page<Notification> findByTypeOrderByCreatedAtDesc(
            Notification.NotificationType type, Pageable pageable);

    Page<Notification> findByTypeAndDeliveryStatusOrderByCreatedAtDesc(
            Notification.NotificationType type, Notification.DeliveryStatus deliveryStatus, Pageable pageable);
}
