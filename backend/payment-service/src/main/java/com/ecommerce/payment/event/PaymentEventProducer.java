package com.ecommerce.payment.event;

import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.PaymentRefund;
import com.ecommerce.payment.exception.ServiceUnavailableException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Publishes payment outcome events to the {@code payment-events} Kafka topic keyed by {@code orderId}.
 *
 * <p>Reuses {@link Payment#getLastEventId()} when retrying a failed publication so downstream
 * consumers can correlate logical retries without treating them as new charges.</p>
 */
@Component
public class PaymentEventProducer {

    private static final Logger logger = LoggerFactory.getLogger(PaymentEventProducer.class);
    public static final String TOPIC = "payment-events";
    private static final long SEND_TIMEOUT_SECONDS = 5L;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    public PaymentEventProducer(KafkaTemplate<String, String> kafkaTemplate, ObjectMapper objectMapper) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Publishes {@code PAYMENT_COMPLETED} matching Order Service's {@code PaymentEventConsumer} contract.
     */
    public void publishPaymentCompletedEvent(Payment payment) {
        Map<String, Object> event = new HashMap<>();
        event.put("eventId", resolveEventId(payment.getLastEventId()));
        event.put("eventType", "PAYMENT_COMPLETED");
        event.put("timestamp", Instant.now().toString());
        event.put("orderId", payment.getOrderId());
        event.put("customerId", payment.getCustomerId());
        event.put("paymentReference", payment.getPaymentReference());
        event.put("amount", payment.getAmount());
        event.put("currency", payment.getCurrency());
        event.put("paymentStatus", payment.getStatus().name());

        sendBlocking(payment.getOrderId(), "PAYMENT_COMPLETED", event);
    }

    /**
     * Publishes {@code PAYMENT_FAILED} so Order Service can fail the order and release reserved stock.
     */
    public void publishPaymentFailedEvent(Payment payment) {
        Map<String, Object> event = new HashMap<>();
        event.put("eventId", resolveEventId(payment.getLastEventId()));
        event.put("eventType", "PAYMENT_FAILED");
        event.put("timestamp", Instant.now().toString());
        event.put("orderId", payment.getOrderId());
        event.put("customerId", payment.getCustomerId());
        event.put("paymentReference", payment.getPaymentReference());
        event.put("failureReason", payment.getFailureReason());
        event.put("paymentStatus", payment.getStatus().name());

        sendBlocking(payment.getOrderId(), "PAYMENT_FAILED", event);
    }

    /**
     * Publishes {@code PAYMENT_REFUNDED} after an authorized refund settles cleanly.
     */
    public void publishPaymentRefundedEvent(Payment payment, PaymentRefund refund) {
        Map<String, Object> event = new HashMap<>();
        event.put("eventId", UUID.randomUUID().toString());
        event.put("eventType", "PAYMENT_REFUNDED");
        event.put("timestamp", Instant.now().toString());
        event.put("orderId", payment.getOrderId());
        event.put("customerId", payment.getCustomerId());
        event.put("paymentReference", payment.getPaymentReference());
        event.put("refundReference", refund.getRefundReference());
        event.put("refundAmount", refund.getAmount());
        event.put("currency", refund.getCurrency());
        event.put("paymentStatus", payment.getStatus().name());

        sendBlocking(payment.getOrderId(), "PAYMENT_REFUNDED", event);
    }

    private String resolveEventId(String storedEventId) {
        return (storedEventId != null && !storedEventId.isBlank()) ? storedEventId : UUID.randomUUID().toString();
    }

    private void sendBlocking(Long orderId, String eventType, Map<String, Object> event) {
        if (kafkaTemplate == null) {
            throw new ServiceUnavailableException("Kafka producer is not configured", "EVENT_PUBLISH_FAILED");
        }
        try {
            String payload = objectMapper.writeValueAsString(event);
            kafkaTemplate.send(TOPIC, String.valueOf(orderId), payload)
                    .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            logger.info("Published {} event for orderId={}", eventType, orderId);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            logger.error("Interrupted while publishing {} event for orderId={}", eventType, orderId, ex);
            throw new ServiceUnavailableException(
                    "Interrupted while publishing payment event", "EVENT_PUBLISH_FAILED", ex);
        } catch (Exception ex) {
            logger.error("Failed to publish {} event for orderId={}: {}", eventType, orderId, ex.getMessage());
            throw new ServiceUnavailableException(
                    "Unable to publish payment event to message broker", "EVENT_PUBLISH_FAILED", ex);
        }
    }
}
